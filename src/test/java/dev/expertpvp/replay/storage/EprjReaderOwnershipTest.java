package dev.expertpvp.replay.storage;

import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.playback.SeekEngine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.MappedByteBuffer;
import java.nio.channels.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;

class EprjReaderOwnershipTest {
    @TempDir Path directory;
    private Path fixture(String name)throws Exception{
        Path target=directory.resolve(name+".eprj");var epoch=new EpochBegin(1,"minecraft:overworld",0,64,0,Reason.MATCH_START,1L);
        var page=EprjWire.pageWithDigest(new SectionPage(1,List.of(2),0,Bytes.EMPTY,KnownMaskMode.FULL,Bytes.EMPTY,Bytes.EMPTY,Bytes.EMPTY,null,List.of(),Bytes.EMPTY));
        var state=new SectionState(1,new SectionPos(0,4,0),1,1,0,2,0,null,Coverage.KNOWN,Reason.UNSPECIFIED,0);
        try(var writer=new EprjJournalWriter(target,new Header(UUID.randomUUID(),0,774,1),EprjLimits.DEFAULT)){
            writer.append(new Frame(0,0,FrameType.META,true,new Meta(CodecBoundsTest.META)));
            writer.append(new Frame(1,0,FrameType.BLOCK_DICTIONARY,true,new BlockDictionary(List.of(new BlockDefinition(1,"minecraft:air",Map.of()),new BlockDefinition(2,"minecraft:stone",Map.of())))));
            writer.append(new Frame(2,0,FrameType.SECTION_PAGE,true,new SectionPages(List.of(page))));
            writer.append(new Frame(3,0,FrameType.EPOCH_BEGIN,true,new EventBatch(FrameType.EPOCH_BEGIN,List.of(new TimedEvent(new Stamp(0,1,1),epoch)))));
            writer.append(new Frame(4,0,FrameType.SECTION_STATE,true,new EventBatch(FrameType.SECTION_STATE,List.of(new TimedEvent(new Stamp(0,2,1),state)))));
            writer.append(new Frame(5,0,FrameType.CHECKPOINT,true,new Checkpoint(new Stamp(0,2,1),epoch,1L,List.of(state),List.of(),List.of(),List.of(),List.of())));
            writer.commit(Reason.MANUAL);
        }
        return target;
    }
    @Test void pagePinRemainsChargedAfterReaderCloseUntilTheLastConsumerReleasesIt()throws Exception{
        ByteBudget shared=new ByteBudget(EprjLimits.DEFAULT.managedBytes());var reader=new EprjJournalReader(fixture("pin"),EprjLimits.DEFAULT,shared);
        var first=reader.leasePage(1);var second=reader.leasePage(1);long pageBytes=reader.telemetry().cachedPageBytes();assertTrue(pageBytes>0);
        reader.close();assertEquals(pageBytes,shared.used());assertEquals(pageBytes,reader.telemetry().cachedPageBytes());
        assertEquals(2,first.page().palette().getFirst());first.close();assertEquals(pageBytes,shared.used());
        second.close();second.close();assertEquals(0,shared.used());assertEquals(0,reader.telemetry().cachedPageBytes());
    }
    @Test void frameAndSceneSessionsShareTheSameAdmissionOwner()throws Exception{
        ByteBudget shared=new ByteBudget(EprjLimits.DEFAULT.managedBytes());
        try(var reader=new EprjJournalReader(fixture("sessions"),EprjLimits.DEFAULT,shared)){
            long metadata=shared.used();
            try(var frame=reader.leaseFrame(2)){assertTrue(shared.used()>metadata);assertTrue(frame.managedBytes()>0);assertInstanceOf(SectionPages.class,frame.frame().payload());}
            assertEquals(metadata,shared.used());
            try(var session=reader.openSession();var engine=new SeekEngine(session,reader.seekIndex())){
                assertTrue(shared.used()>=metadata+16L*1024*1024);
                var result=engine.execute(engine.begin(new Stamp(0,2,0),1L));assertTrue(result.published());
                assertEquals(2,result.scene().sections().get(new SectionPos(0,4,0)).cells().stateAt(0));
            }
            assertTrue(shared.used()<metadata+16L*1024*1024);
        }
        assertEquals(0,shared.used());
    }
    @Test void unverifiedOffsetsAndFailedAdmissionDoNotLeakBudget()throws Exception{
        var policy=new EprjLimits(512L*1024*1024,4L*1024*1024,1024*1024,1024*1024,1_000_000);var shared=new ByteBudget(policy.managedBytes());
        try(var reader=new EprjJournalReader(fixture("bounded"),policy,shared)){
            long before=shared.used();assertThrows(EprjException.class,()->reader.readAt(65));assertEquals(before,shared.used());
            var error=assertThrows(EprjException.class,reader::openSession);assertEquals("MEMORY_LIMIT",error.code());assertEquals(before,shared.used());
        }
        assertEquals(0,shared.used());
    }
    @Test void sizeFailureClosesTheActualOpenedFileChannel()throws Exception{sizeFailure(false);}
    @Test void cleanupFailureIsSuppressedWithoutMaskingThePrimarySizeFailure()throws Exception{sizeFailure(true);}
    private void sizeFailure(boolean failClose)throws Exception{
        Path path=directory.resolve(failClose?"size_close.eprj":"size.eprj");Files.write(path,new byte[64]);
        var shared=new ByteBudget(EprjLimits.DEFAULT.managedBytes());var actual=new AtomicReference<FileChannel>();
        IOException primary=assertThrows(IOException.class,()->new EprjJournalReader(path,EprjLimits.DEFAULT,shared,input->{
            FileChannel channel=FileChannel.open(input,StandardOpenOption.READ);actual.set(channel);return new SizeFailureChannel(channel,failClose);
        }));
        assertEquals("injected-size",primary.getMessage());assertFalse(actual.get().isOpen());assertEquals(0,shared.used());
        assertEquals(failClose?1:0,primary.getSuppressed().length);
        if(failClose)assertEquals("injected-close",primary.getSuppressed()[0].getMessage());
    }
    /** Real file channel with deterministic failure at exactly the metadata query and cleanup boundary. */
    private static final class SizeFailureChannel extends FileChannel {
        private final FileChannel actual;private final boolean failClose;
        SizeFailureChannel(FileChannel actual,boolean failClose){this.actual=actual;this.failClose=failClose;}
        @Override public long size()throws IOException{throw new IOException("injected-size");}
        @Override protected void implCloseChannel()throws IOException{actual.close();if(failClose)throw new IOException("injected-close");}
        @Override public int read(ByteBuffer b)throws IOException{return actual.read(b);}
        @Override public int read(ByteBuffer b,long p)throws IOException{return actual.read(b,p);}
        @Override public long read(ByteBuffer[] b,int o,int l)throws IOException{return actual.read(b,o,l);}
        @Override public int write(ByteBuffer b)throws IOException{return actual.write(b);}
        @Override public int write(ByteBuffer b,long p)throws IOException{return actual.write(b,p);}
        @Override public long write(ByteBuffer[] b,int o,int l)throws IOException{return actual.write(b,o,l);}
        @Override public long position()throws IOException{return actual.position();}
        @Override public FileChannel position(long p)throws IOException{actual.position(p);return this;}
        @Override public FileChannel truncate(long n)throws IOException{actual.truncate(n);return this;}
        @Override public void force(boolean metadata)throws IOException{actual.force(metadata);}
        @Override public long transferTo(long p,long n,WritableByteChannel target)throws IOException{return actual.transferTo(p,n,target);}
        @Override public long transferFrom(ReadableByteChannel source,long p,long n)throws IOException{return actual.transferFrom(source,p,n);}
        @Override public MappedByteBuffer map(MapMode mode,long p,long n)throws IOException{return actual.map(mode,p,n);}
        @Override public FileLock lock(long p,long n,boolean shared)throws IOException{return actual.lock(p,n,shared);}
        @Override public FileLock tryLock(long p,long n,boolean shared)throws IOException{return actual.tryLock(p,n,shared);}
    }
}
