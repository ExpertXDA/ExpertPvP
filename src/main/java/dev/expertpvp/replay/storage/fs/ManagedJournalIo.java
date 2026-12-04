package dev.expertpvp.replay.storage.fs;

import dev.expertpvp.replay.storage.EprjJournalIo;
import dev.expertpvp.replay.storage.EprjException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.*;
import java.nio.file.Path;
import java.util.*;
import java.util.function.BooleanSupplier;

/**
 * Worker-owned journal IO. The caller owns directory pins and scratch admission
 * until every channel has actually closed. This adapter never closes that guard.
 * A failed close remains in this owner; close() can be retried without path IO.
 */
public final class ManagedJournalIo implements EprjJournalIo,AutoCloseable {
    public static final int MAX_OPEN_CHANNELS=4,MAX_CLOSED_IDENTITIES=8;
    public record Diagnostics(int liveChannels,int retainedIdentities,boolean closing,long ownedBytes){}
    private final ManagedFileAccess.GuardedDirectory directory;
    private final long maxBytes;
    private final BooleanSupplier cancellation;
    private final Map<Path,OwnedChannel> open=new LinkedHashMap<>();
    private final Map<Path,FileIdentity> closed=new LinkedHashMap<>();
    // Published journal/index remain charged until this segment owner retires.
    private final Map<Path,Long> lengths=new LinkedHashMap<>();
    private boolean closing;
    public ManagedJournalIo(ManagedFileAccess.GuardedDirectory directory,long maxBytes,BooleanSupplier cancellation){
        this.directory=Objects.requireNonNull(directory);this.cancellation=Objects.requireNonNull(cancellation);
        if(maxBytes<0||maxBytes>ManagedFileAccess.MAX_FILE_BYTES)throw new IllegalArgumentException("Journal byte cap");this.maxBytes=maxBytes;
    }
    private Path owned(Path path)throws IOException {
        Objects.requireNonNull(path);for(Path part:path)if(part.toString().equals(".")||part.toString().equals(".."))throw new ManagedFsException(ManagedFileAccess.Code.UNSAFE_PATH,"Journal path traversal");
        Path result=path.toAbsolutePath().normalize();Path parent=directory.path().toAbsolutePath().normalize();
        if(!parent.equals(result.getParent()))throw new ManagedFsException(ManagedFileAccess.Code.UNSAFE_PATH,"Journal IO admits only direct owned leaves");
        ManagedFileAccess.validateLeaf(result.getFileName().toString());return result;
    }
    private long ownedBytes(){long total=0;for(long length:lengths.values())total=Math.addExact(total,length);return total;}
    public synchronized Diagnostics diagnostics(){return new Diagnostics(open.size(),closed.size(),closing,ownedBytes());}
    @Override public synchronized Channel openNew(Path path,boolean readable)throws IOException {
        if(closing)throw new ClosedChannelException();Path owned=owned(path);
        if(open.size()>=MAX_OPEN_CHANNELS||lengths.size()>=MAX_CLOSED_IDENTITIES)throw new ManagedFsException(ManagedFileAccess.Code.ADMISSION_LIMIT,"Journal IO handle/identity cap");
        if(lengths.containsKey(owned))throw new ManagedFsException(ManagedFileAccess.Code.ALREADY_EXISTS,"Journal IO leaf was already owned");
        var file=directory.createNew(owned.getFileName().toString());var channel=new OwnedChannel(owned,file,readable);open.put(owned,channel);lengths.put(owned,0L);return channel;
    }
    @Override public synchronized void moveClosed(Path source,Path destination)throws IOException {
        if(closing)throw new ClosedChannelException();Path from=owned(source),to=owned(destination);FileIdentity expected=closed.get(from);
        if(expected==null||open.containsKey(from))throw new ManagedFsException(ManagedFileAccess.Code.IDENTITY_MISMATCH,"Move source has no successful close identity");
        var receipt=directory.move(from.getFileName().toString(),directory,to.getFileName().toString(),expected,null);
        if(!receipt.confirmed())throw new ManagedFsException(receipt.code(),"Journal handle move was not confirmed: "+receipt);
        closed.remove(from);lengths.remove(from);lengths.put(to,expected.size());
    }
    /** Stop admission and attempt all owned channel closes, preserving the first failure. */
    @Override public synchronized void close()throws IOException {
        closing=true;IOException first=null;for(var channel:List.copyOf(open.values()))try{channel.close();}catch(IOException failure){if(first==null)first=failure;else first.addSuppressed(failure);}
        if(first!=null)throw first;closed.clear();lengths.clear();
    }
    private final class OwnedChannel implements Channel {
        private final Path path;private final ManagedFileAccess.GuardedFile file;private final boolean readable;
        private boolean closeRequested,physicallyClosed;private FileIdentity pendingIdentity;private IOException identityFailure;
        private OwnedChannel(Path path,ManagedFileAccess.GuardedFile file,boolean readable){this.path=path;this.file=file;this.readable=readable;}
        private void live()throws IOException{if(closeRequested||physicallyClosed)throw new ClosedChannelException();}
        public int read(ByteBuffer buffer)throws IOException{synchronized(ManagedJournalIo.this){live();if(!readable)throw new NonReadableChannelException();return file.channel().read(buffer);}}
        public int write(ByteBuffer buffer)throws IOException{synchronized(ManagedJournalIo.this){
            live();long old=file.channel().size();lengths.put(path,old);int count=Math.min(buffer.remaining(),ManagedFileAccess.SCRATCH_BYTES);long position=file.channel().position();
            long growth=Math.max(0,position+count-old);if(growth>maxBytes-ownedBytes())throw new EprjException("FILE_LIMIT","Managed journal/index/manifest aggregate exceeds admitted match bytes");
            Throwable failure=null;try{return file.channel().write(buffer);}catch(IOException|RuntimeException error){failure=error;throw error;}
            finally{try{lengths.put(path,file.channel().size());}catch(IOException|RuntimeException metadata){if(failure!=null)failure.addSuppressed(metadata);else throw metadata;}}
        }}
        public long position()throws IOException{synchronized(ManagedJournalIo.this){live();return file.channel().position();}}
        public SeekableByteChannel position(long value)throws IOException{synchronized(ManagedJournalIo.this){live();if(value>maxBytes)throw new ManagedFsException(ManagedFileAccess.Code.SIZE_LIMIT,"Journal position exceeds admitted bytes");file.channel().position(value);return this;}}
        public long size()throws IOException{synchronized(ManagedJournalIo.this){live();return file.channel().size();}}
        public SeekableByteChannel truncate(long value)throws IOException{synchronized(ManagedJournalIo.this){live();file.channel().truncate(value);lengths.put(path,file.channel().size());return this;}}
        public void force(boolean metadata)throws IOException{synchronized(ManagedJournalIo.this){live();file.force();}}
        public boolean isOpen(){synchronized(ManagedJournalIo.this){return !physicallyClosed&&file.channel().isOpen();}}
        public void close()throws IOException {
            synchronized(ManagedJournalIo.this){
                if(physicallyClosed)return;
                if(!closeRequested){closeRequested=true;try{pendingIdentity=file.identity(maxBytes,cancellation);}catch(IOException failure){identityFailure=failure;}}
                var receipt=file.closeReceipt();
                if(!receipt.confirmed()){
                    var failure=new ManagedFsException(ManagedFileAccess.Code.CLOSE_UNCERTAIN,"Journal native channel close remains pending");
                    if(identityFailure!=null){failure.addSuppressed(identityFailure);}throw failure;
                }
                physicallyClosed=true;open.remove(path);
                if(identityFailure!=null)throw identityFailure;
                closed.put(path,Objects.requireNonNull(pendingIdentity));
            }
        }
    }
}
