package dev.expertpvp.replay.storage.transport;

import java.io.IOException;
import java.nio.*;
import java.nio.channels.*;
import java.nio.file.Path;

/** Reports physical read-channel close independently of reader/cache disposal or operation completion. */
final class ObservedReadChannel extends FileChannel {
    private final Path path;private final FileChannel input;private final TransportModel.Cancellation owner;
    ObservedReadChannel(Path path,FileChannel input,TransportModel.Cancellation owner){this.path=path;this.input=input;this.owner=owner;}
    @Override public int read(ByteBuffer target)throws IOException{return input.read(target);}
    @Override public int read(ByteBuffer target,long position)throws IOException{return input.read(target,position);}
    @Override public long read(ByteBuffer[] targets,int offset,int length)throws IOException{return input.read(targets,offset,length);}
    @Override public long position()throws IOException{return input.position();}
    @Override public FileChannel position(long position)throws IOException{input.position(position);return this;}
    @Override public long size()throws IOException{return input.size();}
    @Override public long transferTo(long position,long count,WritableByteChannel target)throws IOException{return input.transferTo(position,count,target);}
    @Override public int write(ByteBuffer source){throw new NonWritableChannelException();}
    @Override public int write(ByteBuffer source,long position){throw new NonWritableChannelException();}
    @Override public long write(ByteBuffer[] sources,int offset,int length){throw new NonWritableChannelException();}
    @Override public FileChannel truncate(long size){throw new NonWritableChannelException();}
    @Override public void force(boolean metadata){throw new NonWritableChannelException();}
    @Override public long transferFrom(ReadableByteChannel source,long position,long count){throw new NonWritableChannelException();}
    @Override public MappedByteBuffer map(MapMode mode,long position,long size){throw new UnsupportedOperationException("Transport inputs are not mapped");}
    @Override public FileLock lock(long position,long size,boolean shared){throw new UnsupportedOperationException("Outer storage owns locks");}
    @Override public FileLock tryLock(long position,long size,boolean shared){throw new UnsupportedOperationException("Outer storage owns locks");}
    @Override protected void implCloseChannel()throws IOException{
        IOException failure=null;try{input.close();}catch(IOException close){failure=close;}
        try{owner.readClosed(path,failure==null,failure);}catch(RuntimeException observer){if(failure!=null)failure.addSuppressed(observer);else failure=new IOException("Transport read-close observer failed",observer);}
        if(failure!=null)throw failure;
    }
}
