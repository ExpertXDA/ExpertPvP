package dev.expertpvp.replay.storage.transport;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.*;
import java.nio.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;
import static dev.expertpvp.replay.storage.transport.TransportModel.*;
import dev.expertpvp.replay.storage.*;

class TransportReadLifetimeTest {
    @TempDir Path temp;
    @Test void failedPhysicalCloseNotifiesOwnerWithoutClaimingPositiveReceipt()throws Exception{
        Path path=temp.resolve("read.input");Files.write(path,new byte[]{1,2,3});var actual=FileChannel.open(path,StandardOpenOption.READ);var receipts=new ArrayList<Boolean>();var failures=new ArrayList<IOException>();
        Cancellation observer=new Cancellation(){public boolean cancelled(){return false;}@Override public void readClosed(Path source,boolean confirmed,IOException failure){assertEquals(path,source);receipts.add(confirmed);failures.add(failure);}};
        var wrapper=new ObservedReadChannel(path,new CloseFaultChannel(actual),observer);assertEquals(1,wrapper.read(ByteBuffer.allocate(1)));IOException failure=assertThrows(IOException.class,wrapper::close);assertEquals("injected physical close failure",failure.getMessage());assertEquals(List.of(false),receipts);assertSame(failure,failures.getFirst());assertTrue(actual.isOpen(),"A failed underlying physical close still owns its file descriptor");actual.close();
    }
    @Test void successfulPhysicalClosePrecedesPositiveReceiptAndOccursOnlyOnce()throws Exception{
        Path path=temp.resolve("read.input");Files.write(path,new byte[]{1});var actual=FileChannel.open(path,StandardOpenOption.READ);var count=new AtomicInteger();Cancellation observer=new Cancellation(){public boolean cancelled(){return false;}@Override public void readClosed(Path source,boolean confirmed,IOException failure){assertFalse(actual.isOpen());assertTrue(confirmed);assertNull(failure);count.incrementAndGet();}};
        var wrapper=new ObservedReadChannel(path,actual,observer);wrapper.close();wrapper.close();assertEquals(1,count.get());
    }
    @Test void forceFailureLeavesCallerOwnedStagingHandleAndOriginalUnchanged()throws Exception{
        UUID recording=UUID.randomUUID();Path source=TransportFixture.journal(temp.resolve("source"),recording);byte[] original=Files.readAllBytes(source);Path staging=Files.createDirectory(temp.resolve("operation"));var handles=new ArrayList<FileChannel>();var receipts=new AtomicInteger();var budget=new ByteBudget(96L*1024*1024);
        Cancellation observer=new Cancellation(){public boolean cancelled(){return false;}@Override public void readClosed(Path path,boolean confirmed,IOException failure){assertTrue(confirmed);assertNull(failure);receipts.incrementAndGet();}};
        try{assertThrows(IOException.class,()->new ReplayTransport(TransportLimits.DEFAULT,budget).stageImport(source,staging,UUID::randomUUID,path->{var channel=FileChannel.open(path,StandardOpenOption.CREATE_NEW,StandardOpenOption.READ,StandardOpenOption.WRITE);handles.add(channel);return new OutputTarget(path,channel,()->{throw new IOException("injected force failure");});},observer));assertEquals(1,handles.size());assertTrue(handles.getFirst().isOpen());assertTrue(receipts.get()>0);assertEquals(0,budget.used());assertArrayEquals(original,Files.readAllBytes(source));}finally{for(var channel:handles)channel.close();}
    }
    private static final class CloseFaultChannel extends FileChannel {
        final FileChannel actual;CloseFaultChannel(FileChannel actual){this.actual=actual;}
        @Override public int read(ByteBuffer target)throws IOException{return actual.read(target);}@Override public int read(ByteBuffer target,long position)throws IOException{return actual.read(target,position);}@Override public long read(ByteBuffer[] targets,int offset,int length)throws IOException{return actual.read(targets,offset,length);}
        @Override public long position()throws IOException{return actual.position();}@Override public FileChannel position(long position)throws IOException{actual.position(position);return this;}@Override public long size()throws IOException{return actual.size();}
        @Override public long transferTo(long position,long count,WritableByteChannel target)throws IOException{return actual.transferTo(position,count,target);}@Override public int write(ByteBuffer source){throw new NonWritableChannelException();}@Override public int write(ByteBuffer source,long position){throw new NonWritableChannelException();}@Override public long write(ByteBuffer[] sources,int offset,int length){throw new NonWritableChannelException();}
        @Override public FileChannel truncate(long size){throw new NonWritableChannelException();}@Override public void force(boolean metadata){throw new NonWritableChannelException();}@Override public long transferFrom(ReadableByteChannel source,long position,long count){throw new NonWritableChannelException();}
        @Override public MappedByteBuffer map(MapMode mode,long position,long size){throw new UnsupportedOperationException();}@Override public FileLock lock(long position,long size,boolean shared){throw new UnsupportedOperationException();}@Override public FileLock tryLock(long position,long size,boolean shared){throw new UnsupportedOperationException();}
        @Override protected void implCloseChannel()throws IOException{throw new IOException("injected physical close failure");}
    }
}
