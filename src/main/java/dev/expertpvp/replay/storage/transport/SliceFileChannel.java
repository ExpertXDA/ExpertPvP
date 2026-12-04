package dev.expertpvp.replay.storage.transport;

import java.io.IOException;
import java.nio.*;
import java.nio.channels.*;
import static dev.expertpvp.replay.storage.transport.TransportIo.require;

/** Read-only channel with offsets relative to the journal inside a bundle. */
final class SliceFileChannel extends FileChannel {
    private final FileChannel input;private final long start,length;private final TransportModel.Cancellation cancel;private long position;
    SliceFileChannel(FileChannel input,long start,long length,TransportModel.Cancellation cancel)throws IOException{this.input=input;this.start=start;this.length=length;this.cancel=cancel;try{require(start>=0&&length>=0&&start<=input.size()&&length<=input.size()-start,"BUNDLE_EXTENT","Journal slice exceeds input");}catch(IOException failure){try{input.close();}catch(IOException cleanup){failure.addSuppressed(cleanup);}throw failure;}}
    @Override public int read(ByteBuffer target,long at)throws IOException{cancel.check();if(at<0)throw new IllegalArgumentException("Negative slice offset");if(!target.hasRemaining())return 0;if(at>=length)return -1;int limit=target.limit();target.limit(target.position()+(int)Math.min(target.remaining(),length-at));try{return input.read(target,start+at);}finally{target.limit(limit);}}
    @Override public int read(ByteBuffer target)throws IOException{int count=read(target,position);if(count>0)position+=count;return count;}
    @Override public long read(ByteBuffer[] targets,int offset,int count)throws IOException{if(offset<0||count<0||offset>targets.length-count)throw new IndexOutOfBoundsException();long total=0;for(int i=offset;i<offset+count;i++){int n=read(targets[i]);if(n<0)return total==0?-1:total;total+=n;if(targets[i].hasRemaining())break;}return total;}
    @Override public long position(){return position;}
    @Override public FileChannel position(long at){if(at<0)throw new IllegalArgumentException("Negative slice position");position=at;return this;}
    @Override public long size(){return length;}
    @Override public long transferTo(long at,long count,WritableByteChannel target)throws IOException{if(at<0||count<0)throw new IllegalArgumentException();return at>=length?0:input.transferTo(start+at,Math.min(count,length-at),target);}
    @Override public int write(ByteBuffer source){throw new NonWritableChannelException();}
    @Override public int write(ByteBuffer source,long at){throw new NonWritableChannelException();}
    @Override public long write(ByteBuffer[] sources,int offset,int count){throw new NonWritableChannelException();}
    @Override public FileChannel truncate(long size){throw new NonWritableChannelException();}
    @Override public void force(boolean metadata){throw new NonWritableChannelException();}
    @Override public long transferFrom(ReadableByteChannel source,long at,long count){throw new NonWritableChannelException();}
    @Override public MappedByteBuffer map(MapMode mode,long at,long count){throw new UnsupportedOperationException("Transport journal views are not mapped");}
    @Override public FileLock lock(long at,long count,boolean shared){throw new UnsupportedOperationException("Outer storage service owns locks");}
    @Override public FileLock tryLock(long at,long count,boolean shared){throw new UnsupportedOperationException("Outer storage service owns locks");}
    @Override protected void implCloseChannel()throws IOException{input.close();}
}
