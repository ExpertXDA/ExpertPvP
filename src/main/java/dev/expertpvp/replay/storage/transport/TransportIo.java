package dev.expertpvp.replay.storage.transport;

import dev.expertpvp.replay.model.EprjModel.Bytes;
import dev.expertpvp.replay.storage.EprjException;
import java.io.*;
import java.nio.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.security.*;
import java.util.*;
import static dev.expertpvp.replay.storage.transport.TransportModel.*;

/** Static checks complement, and never replace, the caller's native ancestry/leaf guards. No path is deleted. */
final class TransportIo {
    static final int SCRATCH=65536;
    record Identity(Object key,FileTime created,FileTime modified,long size,Path real){}
    private TransportIo(){}
    static void require(boolean condition,String code,String message)throws EprjException{if(!condition)throw new EprjException(code,message);}
    static Path file(Path input)throws IOException{
        Path path=input.toAbsolutePath().normalize();parents(path.getParent());var a=attrs(path);
        require(a.isRegularFile()&&!a.isSymbolicLink()&&!a.isOther(),"TRANSPORT_PATH","Input must be an ordinary non-reparse file");real(path);return path;
    }
    static void parents(Path path)throws IOException{
        require(path!=null&&path.getRoot()!=null,"TRANSPORT_PATH","Absolute directory required");Path at=path.getRoot();
        for(Path part:path){at=at.resolve(part);var a=attrs(at);require(a.isDirectory()&&!a.isSymbolicLink()&&!a.isOther(),"TRANSPORT_PATH","Directory is not an ordinary non-reparse directory");real(at);}
    }
    static Path emptyDirectory(Path input)throws IOException{
        Path path=input.toAbsolutePath().normalize();parents(path.getParent());
        if(!Files.exists(path,LinkOption.NOFOLLOW_LINKS))Files.createDirectory(path);
        parents(path);try(var entries=Files.newDirectoryStream(path)){require(!entries.iterator().hasNext(),"TRANSPORT_STAGING","Operation staging must be empty");}return path;
    }
    static void absent(Path path)throws IOException{parents(path.toAbsolutePath().normalize().getParent());require(!Files.exists(path,LinkOption.NOFOLLOW_LINKS),"TRANSPORT_EXISTS","Destination already exists");}
    private static BasicFileAttributes attrs(Path path)throws IOException{return Files.readAttributes(path,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);}
    private static void real(Path path)throws IOException{require(path.toRealPath().equals(path.toRealPath(LinkOption.NOFOLLOW_LINKS)),"TRANSPORT_PATH","Unexpected linked path");}
    static Identity identity(Path path)throws IOException{file(path);var a=attrs(path);return new Identity(a.fileKey(),a.creationTime(),a.lastModifiedTime(),a.size(),path.toRealPath(LinkOption.NOFOLLOW_LINKS));}
    static void unchanged(Path path,Identity before)throws IOException{require(before.equals(identity(path)),"SOURCE_CHANGED","Transport input changed during operation");}
    static MessageDigest digest(){try{return MessageDigest.getInstance("SHA-256");}catch(NoSuchAlgorithmException failure){throw new IllegalStateException(failure);}}
    static FileChannel read(Path path,Cancellation owner)throws IOException{return new ObservedReadChannel(path,FileChannel.open(path,StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS),owner);}
    static long add(long left,long right)throws EprjException{require(left>=0&&right>=0&&right<=Long.MAX_VALUE-left,"TRANSPORT_LIMIT","Byte count overflow");return left+right;}
    static UUID uuid(ByteBuffer bytes){var order=bytes.order();bytes.order(ByteOrder.BIG_ENDIAN);UUID id=new UUID(bytes.getLong(),bytes.getLong());bytes.order(order);return id;}
    static void uuid(ByteBuffer bytes,UUID id){var order=bytes.order();bytes.order(ByteOrder.BIG_ENDIAN);bytes.putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits());bytes.order(order);}
    static Bytes hash(Path path,long maximum,byte[] scratch,Cancellation cancel)throws IOException{
        Identity before=identity(path);require(before.size()<=maximum,"TRANSPORT_LIMIT","Input exceeds admitted byte limit");var digest=digest();
        try(var input=read(path,cancel)){copy(input,0,before.size(),null,digest,scratch,cancel);}
        unchanged(path,before);return new Bytes(digest.digest());
    }
    static Bytes hashRange(Path path,long offset,long length,byte[] scratch,Cancellation cancel)throws IOException{var digest=digest();try(var input=read(path,cancel)){copy(input,offset,length,null,digest,scratch,cancel);}return new Bytes(digest.digest());}
    static void readAt(SeekableByteChannel input,ByteBuffer target,long position,Cancellation cancel)throws IOException{
        input.position(position);int stalls=0;while(target.hasRemaining()){cancel.check();int n=input.read(target);if(n<0)throw new EprjException("TRANSPORT_TRUNCATED","Unexpected transport EOF");if(n==0){if(++stalls>16)throw new IOException("Transport input made no progress");}else stalls=0;}
    }
    static void write(SeekableByteChannel output,ByteBuffer bytes,Cancellation cancel)throws IOException{
        int stalls=0;while(bytes.hasRemaining()){cancel.check();int n=output.write(bytes);if(n==0){if(++stalls>16)throw new IOException("Transport output made no progress");}else stalls=0;}
    }
    static void copy(SeekableByteChannel input,long offset,long length,SeekableByteChannel output,MessageDigest digest,byte[] scratch,Cancellation cancel)throws IOException{
        require(offset>=0&&length>=0&&offset<=input.size()&&length<=input.size()-offset,"TRANSPORT_TRUNCATED","Invalid input extent");input.position(offset);long copied=0;
        while(copied<length){cancel.check();int count=(int)Math.min(scratch.length,length-copied);ByteBuffer buffer=ByteBuffer.wrap(scratch,0,count);int stalls=0;
            while(buffer.hasRemaining()){int n=input.read(buffer);if(n<0)throw new EprjException("TRANSPORT_TRUNCATED","Input shortened during copy");if(n==0){if(++stalls>16)throw new IOException("Transport copy made no progress");}else stalls=0;}
            if(digest!=null)digest.update(scratch,0,count);if(output!=null)write(output,ByteBuffer.wrap(scratch,0,count),cancel);copied+=count;
        }
    }
    static OutputTarget output(OutputFactory factory,Path destination)throws IOException{absent(destination);var target=factory.create(destination);require(target.path().toAbsolutePath().normalize().equals(destination.toAbsolutePath().normalize())&&target.channel().isOpen()&&target.channel().size()==0&&target.channel().position()==0,"TRANSPORT_OUTPUT","Output factory must supply the exact empty CREATE_NEW leaf");return target;}
    static Bytes copyTo(Path source,long offset,long length,OutputTarget target,byte[] scratch,Cancellation cancel)throws IOException{
        var digest=digest();try(var input=read(source,cancel)){copy(input,offset,length,target.channel(),digest,scratch,cancel);}target.force().run();return new Bytes(digest.digest());
    }
    /** Compatibility only: production supplies root's native deny-write/delete-sharing factory. */
    static final class NioOutputs implements OutputFactory,AutoCloseable {
        private final List<FileChannel> channels=new ArrayList<>();
        public OutputTarget create(Path path)throws IOException{absent(path);var channel=FileChannel.open(path,StandardOpenOption.CREATE_NEW,StandardOpenOption.READ,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);channels.add(channel);return new OutputTarget(path,channel,()->channel.force(true));}
        public void close()throws IOException{IOException failure=null;for(var channel:channels)try{channel.close();}catch(IOException error){if(failure==null)failure=error;else failure.addSuppressed(error);}if(failure!=null)throw failure;}
    }
}
