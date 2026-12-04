package dev.expertpvp.replay.player;

import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.storage.*;
import dev.expertpvp.replay.storage.fs.FileIdentity;
import dev.expertpvp.replay.storage.library.StorageModel.Publication;
import java.io.*;
import java.nio.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

/** Actual reader channels plus a controlled lease receipt, without Minecraft/render/FS-guard claims. */
class ManagedReplaySourceTest {
    @TempDir Path root;
    static final String META="{\"gameVersion\":\"1.21.11\",\"modVersion\":\"0.3.0-alpha.1\",\"formatFeatures\":[\"payload-schema-1\"],\"dictionaryVersion\":1,\"capturePolicy\":\"CLIENT_OBSERVED_BOUNDED\",\"privacyFlags\":{\"recordChat\":false,\"recordTokens\":false,\"recordHiddenInventories\":false,\"uploadTelemetry\":false}}";
    static void append(EprjJournalWriter writer)throws IOException {
        var epoch=new EpochBegin(1,"minecraft:overworld",0,64,0,Reason.MATCH_START,1L);
        writer.append(new Frame(0,0,FrameType.META,true,new Meta(META)));
        writer.append(new Frame(1,0,FrameType.EPOCH_BEGIN,true,new EventBatch(FrameType.EPOCH_BEGIN,List.of(new TimedEvent(new Stamp(0,1,1),epoch)))));
        writer.append(new Frame(2,0,FrameType.CHECKPOINT,true,new Checkpoint(new Stamp(0,1,1),epoch,1L,List.of(),List.of(),List.of(),List.of(),List.of())));
    }
    private Path fixture(UUID id)throws Exception {
        Path path=root.resolve(id+".eprj");try(var writer=new EprjJournalWriter(path,new Header(id,0,774,1),EprjLimits.DEFAULT)){append(writer);writer.commit(Reason.MANUAL);}return path;
    }
    private static final class Lease implements ReplayFileSource.ManagedReadLease {
        final Path path;final UUID id;final Publication publication;final FileIdentity identity;final CompletableFuture<Void> released=new CompletableFuture<>();
        boolean requested,confirmed,uncertain;
        Lease(Path path,UUID id,Publication publication)throws Exception {this(path,id,publication,HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path))));}
        Lease(Path path,UUID id,Publication publication,String sha)throws Exception {this.path=path;this.id=id;this.publication=publication;identity=new FileIdentity("0".repeat(16),"1".repeat(32),path.toString(),Files.size(path),sha,1);}
        public Path path(){return path;}public UUID recordingId(){return id;}public FileIdentity expectedIdentity(){return identity;}public Publication publication(){return publication;}
        public void close(){requested=true;}public void retainCloseUncertain(String detail){uncertain=true;}public CompletableFuture<Void> closedFuture(){return released;}public boolean confirmedClosed(){return confirmed;}
        void confirm(){confirmed=true;released.complete(null);}
    }
    private static FileChannel open(Path path)throws IOException{return FileChannel.open(path,StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS);}
    @Test void heldSelectionAndDeferredRetirementKeepReaderAndPermitAliveUntilFinalReceipt()throws Exception {
        UUID id=UUID.randomUUID();var lease=new Lease(fixture(id),id,Publication.READY);var budget=new ByteBudget(EprjLimits.DEFAULT.managedBytes());var queue=new ArrayDeque<Runnable>();var disposed=new AtomicBoolean();var actual=new AtomicReference<FileChannel>();
        var source=new ReplayFileSource(lease,budget,()->false,queue::add,()->disposed.set(true),path->{var channel=open(path);actual.set(channel);return channel;});
        var selection=source.seek(new Stamp(0,Long.MAX_VALUE,Long.MAX_VALUE),()->false);source.closeAnchor();assertTrue(actual.get().isOpen());assertFalse(lease.requested);
        selection.close();assertEquals(1,queue.size());assertTrue(actual.get().isOpen());assertFalse(lease.requested);
        queue.remove().run();assertFalse(actual.get().isOpen());assertTrue(lease.requested);assertFalse(disposed.get());assertEquals(0,budget.used());
        lease.confirm();assertTrue(disposed.get());
    }
    @Test void failedPermitReceiptNeverReportsSourceDisposedEvenAfterReaderClosed()throws Exception {
        UUID id=UUID.randomUUID();var lease=new Lease(fixture(id),id,Publication.READY);var budget=new ByteBudget(EprjLimits.DEFAULT.managedBytes());var disposed=new AtomicBoolean();
        var source=new ReplayFileSource(lease,budget,()->false,Runnable::run,()->disposed.set(true),ManagedReplaySourceTest::open);source.closeAnchor();assertTrue(lease.requested);
        lease.released.completeExceptionally(new IOException("native permit close uncertain"));assertFalse(disposed.get());assertFalse(lease.confirmedClosed());assertEquals(0,budget.used());
    }
    @Test void physicalCloseFailureRetainsLeaseAndNeverEmitsSuccessfulDisposal()throws Exception {
        UUID id=UUID.randomUUID();var lease=new Lease(fixture(id),id,Publication.READY);var budget=new ByteBudget(EprjLimits.DEFAULT.managedBytes());var disposed=new AtomicBoolean();var actual=new AtomicReference<FileChannel>();
        var source=new ReplayFileSource(lease,budget,()->false,Runnable::run,()->disposed.set(true),path->{var channel=open(path);actual.set(channel);return new CloseFaultChannel(channel,false);});
        assertThrows(UncheckedIOException.class,source::closeAnchor);assertTrue(actual.get().isOpen());assertTrue(lease.uncertain);assertFalse(lease.requested);assertFalse(disposed.get());assertEquals(0,budget.used());
        actual.get().close();assertFalse(disposed.get(),"A separate unobserved test cleanup is not a reader close receipt");
    }
    @Test void constructorFailureWithConfirmedPhysicalCloseStillWaitsForPermitReceipt()throws Exception {
        UUID id=UUID.randomUUID();Path path=root.resolve("broken");Files.write(path,new byte[2]);var lease=new Lease(path,id,Publication.READY);var budget=new ByteBudget(EprjLimits.DEFAULT.managedBytes());var disposed=new AtomicBoolean();var actual=new AtomicReference<FileChannel>();
        assertThrows(IOException.class,()->new ReplayFileSource(lease,budget,()->false,Runnable::run,()->disposed.set(true),input->{var channel=open(input);actual.set(channel);return channel;}));
        assertFalse(actual.get().isOpen());assertTrue(lease.requested);assertFalse(disposed.get());lease.confirm();assertTrue(disposed.get());assertEquals(0,budget.used());
    }
    @Test void constructorFailureWithUnconfirmedPhysicalCloseDoesNotReleasePermit()throws Exception {
        UUID id=UUID.randomUUID();Path path=fixture(id);var lease=new Lease(path,id,Publication.READY);var budget=new ByteBudget(EprjLimits.DEFAULT.managedBytes());var disposed=new AtomicBoolean();var actual=new AtomicReference<FileChannel>();
        var failure=assertThrows(IOException.class,()->new ReplayFileSource(lease,budget,()->false,Runnable::run,()->disposed.set(true),input->{var channel=open(input);actual.set(channel);return new CloseFaultChannel(channel,true);}));
        assertEquals("injected size",failure.getMessage());assertTrue(actual.get().isOpen());assertTrue(lease.uncertain);assertFalse(lease.requested);assertFalse(disposed.get());assertEquals(0,budget.used());actual.get().close();
    }
    @Test void recoveredPrefixRequiresExplicitIdentityAndDoesNotBecomeReady()throws Exception {
        UUID id=UUID.randomUUID();Path ready=fixture(id);long footer;
        try(var reader=new EprjJournalReader(ready,EprjLimits.DEFAULT)){footer=reader.frames().getLast().offset();}
        Path recovered=root.resolve("recovered.eprj");Files.write(recovered,Arrays.copyOf(Files.readAllBytes(ready),(int)footer));var budget=new ByteBudget(EprjLimits.DEFAULT.managedBytes());
        assertThrows(EprjException.class,()->new ReplayFileSource(recovered,budget,()->false,Runnable::run,()->{}));
        var lease=new Lease(recovered,id,Publication.RECOVERED_PARTIAL);var disposed=new AtomicBoolean();var source=new ReplayFileSource(lease,budget,()->false,Runnable::run,()->disposed.set(true),ManagedReplaySourceTest::open);
        assertTrue(source.info().recoveredPartial());assertEquals(Publication.RECOVERED_PARTIAL,source.info().publication());
        try(var selected=source.seek(new Stamp(0,Long.MAX_VALUE,Long.MAX_VALUE),()->false)){assertEquals(1,selected.before().epoch().epochId());}
        source.closeAnchor();assertFalse(disposed.get());lease.confirm();assertTrue(disposed.get());assertEquals(0,budget.used());
        var invalid=new Lease(recovered,id,Publication.RECOVERED_PARTIAL,"0".repeat(64));assertEquals("RECOVERED_PROOF",assertThrows(EprjException.class,()->new ReplayFileSource(invalid,budget,()->false,Runnable::run,()->{},ManagedReplaySourceTest::open)).code());assertTrue(invalid.requested);
    }
    @Test void mismatchedHeaderUuidAndPreOpenCancellationCloseUnusedPermit()throws Exception {
        UUID id=UUID.randomUUID();Path file=fixture(id);var budget=new ByteBudget(EprjLimits.DEFAULT.managedBytes());var wrong=new Lease(file,UUID.randomUUID(),Publication.READY);
        assertEquals("MANAGED_IDENTITY",assertThrows(EprjException.class,()->new ReplayFileSource(wrong,budget,()->false,Runnable::run,()->{},ManagedReplaySourceTest::open)).code());assertTrue(wrong.requested);
        var cancelled=new Lease(file,id,Publication.READY);AtomicInteger opens=new AtomicInteger();assertThrows(InterruptedIOException.class,()->new ReplayFileSource(cancelled,budget,()->true,Runnable::run,()->{},path->{opens.incrementAndGet();return open(path);}));assertEquals(0,opens.get());assertTrue(cancelled.requested);assertEquals(0,budget.used());
    }
    private static final class CloseFaultChannel extends FileChannel {
        final FileChannel actual;final boolean failSize;CloseFaultChannel(FileChannel actual,boolean failSize){this.actual=actual;this.failSize=failSize;}
        public long size()throws IOException{if(failSize)throw new IOException("injected size");return actual.size();}
        protected void implCloseChannel()throws IOException{throw new IOException("injected physical close before actual close");}
        public int read(ByteBuffer buffer)throws IOException{return actual.read(buffer);}public int read(ByteBuffer buffer,long p)throws IOException{return actual.read(buffer,p);}public long read(ByteBuffer[] buffers,int o,int n)throws IOException{return actual.read(buffers,o,n);}
        public int write(ByteBuffer buffer)throws IOException{return actual.write(buffer);}public int write(ByteBuffer buffer,long p)throws IOException{return actual.write(buffer,p);}public long write(ByteBuffer[] buffers,int o,int n)throws IOException{return actual.write(buffers,o,n);}
        public long position()throws IOException{return actual.position();}public FileChannel position(long p)throws IOException{actual.position(p);return this;}public FileChannel truncate(long n)throws IOException{actual.truncate(n);return this;}public void force(boolean metadata)throws IOException{actual.force(metadata);}
        public long transferTo(long p,long n,WritableByteChannel target)throws IOException{return actual.transferTo(p,n,target);}public long transferFrom(ReadableByteChannel source,long p,long n)throws IOException{return actual.transferFrom(source,p,n);}
        public MappedByteBuffer map(MapMode mode,long p,long n)throws IOException{return actual.map(mode,p,n);}public FileLock lock(long p,long n,boolean shared)throws IOException{return actual.lock(p,n,shared);}public FileLock tryLock(long p,long n,boolean shared)throws IOException{return actual.tryLock(p,n,shared);}
    }
}
