package dev.expertpvp.replay.storage;

import dev.expertpvp.replay.model.EprjModel.*;
import java.io.*;
import java.nio.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class RecoveredReaderAdmissionTest {
    @TempDir Path root;
    private Path ready()throws Exception {
        UUID id=UUID.randomUUID();Path path=root.resolve(id+".eprj");
        var epoch=new EpochBegin(1,"minecraft:overworld",0,0,0,Reason.MATCH_START,1L);
        try(var writer=new EprjJournalWriter(path,new Header(id,123,774,1),EprjLimits.DEFAULT)){
            writer.append(new Frame(0,0,FrameType.META,true,new Meta(CodecBoundsTest.META)));
            writer.append(new Frame(1,0,FrameType.EPOCH_BEGIN,true,new EventBatch(FrameType.EPOCH_BEGIN,List.of(new TimedEvent(new Stamp(0,1,1),epoch)))));
            writer.append(new Frame(2,0,FrameType.CHECKPOINT,true,new Checkpoint(new Stamp(0,1,1),epoch,1L,List.of(),List.of(),List.of(),List.of(),List.of())));
            writer.commit(Reason.MANUAL);
        }
        return path;
    }
    private static String sha(Path path)throws Exception { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path))); }
    @Test void recoveredCopyNeedsExactExplicitProofAndNeverBecomesReady()throws Exception {
        Path ready=ready();byte[] original=Files.readAllBytes(ready);Path part=root.resolve("interrupted.eprj.part");Files.write(part,Arrays.copyOf(original,original.length-7));
        Path destination=Files.createDirectory(root.resolve("recovered"));var result=EprjRecovery.recover(part,destination,EprjLimits.DEFAULT);
        ByteBudget budget=new ByteBudget(EprjLimits.DEFAULT.managedBytes());
        try(var reader=new EprjJournalReader(result.recoveredJournal(),EprjLimits.DEFAULT,budget)) {
            assertEquals(EprjJournalReader.Status.RECOVERABLE,reader.status());assertThrows(EprjException.class,reader::openSession);assertThrows(EprjException.class,reader::openRecoveredSession);
            var bad=new EprjJournalReader.RecoveredPrefix(reader.header().recordingId(),Files.size(result.recoveredJournal()),"0".repeat(64));
            assertThrows(EprjException.class,()->reader.authorizeRecoveredPrefix(bad,()->false));assertThrows(EprjException.class,reader::openRecoveredSession);
            var proof=new EprjJournalReader.RecoveredPrefix(reader.header().recordingId(),Files.size(result.recoveredJournal()),sha(result.recoveredJournal()));
            assertThrows(InterruptedIOException.class,()->reader.authorizeRecoveredPrefix(proof,()->true));
            reader.authorizeRecoveredPrefix(proof,()->false);
            try(var session=reader.openRecoveredSession();var cursor=session.eventsAfter(null)) { assertTrue(cursor.hasNext());assertEquals(1,cursor.next().stamp().eventSeq());assertFalse(cursor.hasNext()); }
            assertEquals(EprjJournalReader.Status.RECOVERABLE,reader.status());assertThrows(EprjException.class,reader::openSession);
        }
        assertEquals(0,budget.used());assertArrayEquals(Arrays.copyOf(original,original.length-7),Files.readAllBytes(part));
    }
    @Test void trailingDamagedBytesCannotBeAdmittedAsRecoveredCopy()throws Exception {
        Path ready=ready();byte[] bytes=Files.readAllBytes(ready);Path part=root.resolve("bad_tail.eprj.part");Files.write(part,Arrays.copyOf(bytes,bytes.length-7));
        try(var reader=new EprjJournalReader(part,EprjLimits.DEFAULT)) {
            var proof=new EprjJournalReader.RecoveredPrefix(reader.header().recordingId(),Files.size(part),sha(part));
            assertTrue(reader.prefixScan().validEndOffset()<Files.size(part));assertThrows(EprjException.class,()->reader.authorizeRecoveredPrefix(proof,()->false));
        }
    }
    @Test void actualCloseFailureCannotBecomePositiveReceiptFromLogicalClosedFlag()throws Exception {
        Path path=ready();var actual=FileChannel.open(path,StandardOpenOption.READ);AtomicInteger reports=new AtomicInteger();AtomicBoolean confirmed=new AtomicBoolean(true);
        var reader=new EprjJournalReader(path,EprjLimits.DEFAULT,new ByteBudget(EprjLimits.DEFAULT.managedBytes()),ignored->new FailingCloseChannel(actual),(safe,failure)->{
            reports.incrementAndGet();confirmed.set(safe);assertNotNull(failure);
        });
        try {
            assertThrows(IOException.class,reader::close);assertTrue(reader.telemetry().closed());assertTrue(actual.isOpen());assertFalse(reader.physicalCloseConfirmed());
            reader.close();assertEquals(1,reports.get());assertFalse(confirmed.get());assertTrue(actual.isOpen());
        }finally { actual.close(); }
    }
    @Test void positiveReceiptArrivesOnlyAfterActualFileChannelClosed()throws Exception {
        Path path=ready();var actual=new AtomicReference<FileChannel>();AtomicInteger reports=new AtomicInteger();
        var reader=new EprjJournalReader(path,EprjLimits.DEFAULT,new ByteBudget(EprjLimits.DEFAULT.managedBytes()),input->{var channel=FileChannel.open(input,StandardOpenOption.READ);actual.set(channel);return channel;},(safe,failure)->{
            assertTrue(safe);assertNull(failure);assertFalse(actual.get().isOpen());reports.incrementAndGet();
        });
        assertEquals(0,reports.get());reader.close();reader.close();assertEquals(1,reports.get());assertTrue(reader.physicalCloseConfirmed());
    }
    /** Intentionally fails BEFORE closing its real OS channel, then the fixture closes it explicitly. */
    private static final class FailingCloseChannel extends FileChannel {
        private final FileChannel actual;
        FailingCloseChannel(FileChannel actual){this.actual=actual;}
        @Override protected void implCloseChannel()throws IOException { throw new IOException("injected-before-physical-close"); }
        @Override public int read(ByteBuffer b)throws IOException{return actual.read(b);}
        @Override public int read(ByteBuffer b,long p)throws IOException{return actual.read(b,p);}
        @Override public long read(ByteBuffer[] b,int o,int l)throws IOException{return actual.read(b,o,l);}
        @Override public int write(ByteBuffer b)throws IOException{return actual.write(b);}
        @Override public int write(ByteBuffer b,long p)throws IOException{return actual.write(b,p);}
        @Override public long write(ByteBuffer[] b,int o,int l)throws IOException{return actual.write(b,o,l);}
        @Override public long position()throws IOException{return actual.position();}
        @Override public FileChannel position(long p)throws IOException{actual.position(p);return this;}
        @Override public FileChannel truncate(long n)throws IOException{actual.truncate(n);return this;}
        @Override public long size()throws IOException{return actual.size();}
        @Override public void force(boolean metadata)throws IOException{actual.force(metadata);}
        @Override public long transferTo(long p,long n,WritableByteChannel target)throws IOException{return actual.transferTo(p,n,target);}
        @Override public long transferFrom(ReadableByteChannel source,long p,long n)throws IOException{return actual.transferFrom(source,p,n);}
        @Override public MappedByteBuffer map(MapMode mode,long p,long n)throws IOException{return actual.map(mode,p,n);}
        @Override public FileLock lock(long p,long n,boolean shared)throws IOException{return actual.lock(p,n,shared);}
        @Override public FileLock tryLock(long p,long n,boolean shared)throws IOException{return actual.tryLock(p,n,shared);}
    }
}
