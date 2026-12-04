package dev.expertpvp.replay.storage.fs;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.*;
import java.nio.file.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ManagedJournalIoTest {
    private static Path fixture()throws IOException {org.junit.jupiter.api.Assumptions.assumeTrue(ManagedFileAccess.supported());return Files.createTempDirectory("expertpvp-p5-journal-io-");}
    @Test void liveChannelIsPinnedAndClosedMoveVerifiesSameIdentity()throws Exception {
        Path root=fixture();var access=new ManagedFileAccess(root);
        try(var directory=access.pin(root,false);var io=new ManagedJournalIo(directory,1024,()->false)){
            Path part=root.resolve("recording.part"),target=root.resolve("recording.eprj");
            var channel=io.openNew(part,false);channel.write(ByteBuffer.wrap(new byte[]{1,2,3}));channel.force(true);
            assertThrows(NonReadableChannelException.class,()->channel.read(ByteBuffer.allocate(1)));assertThrows(IOException.class,()->Files.move(part,target));
            assertThrows(ManagedFsException.class,()->io.moveClosed(part,target));channel.close();assertFalse(channel.isOpen());assertEquals(1,io.diagnostics().retainedIdentities());
            io.moveClosed(part,target);assertArrayEquals(new byte[]{1,2,3},Files.readAllBytes(target));assertFalse(Files.exists(part));assertEquals(0,io.diagnostics().retainedIdentities());
        }assertEquals(0,access.diagnostics().liveHandles());
    }
    @Test void substitutedClosedSourceIsRejectedAndReplacementPreserved()throws Exception {
        Path root=fixture();var access=new ManagedFileAccess(root);
        try(var directory=access.pin(root,false);var io=new ManagedJournalIo(directory,1024,()->false)){
            Path part=root.resolve("part"),target=root.resolve("target");try(var channel=io.openNew(part,true)){channel.write(ByteBuffer.wrap(new byte[]{1,2}));channel.position(0);var read=ByteBuffer.allocate(2);assertEquals(2,channel.read(read));}
            Files.move(part,root.resolve("original-preserved"));Files.write(part,new byte[]{8,9});
            var failure=assertThrows(ManagedFsException.class,()->io.moveClosed(part,target));assertEquals(ManagedFileAccess.Code.IDENTITY_MISMATCH,failure.code());assertArrayEquals(new byte[]{8,9},Files.readAllBytes(part));assertArrayEquals(new byte[]{1,2},Files.readAllBytes(root.resolve("original-preserved")));assertFalse(Files.exists(target));
        }assertEquals(0,access.diagnostics().liveHandles());
    }
    @Test void hashCancellationStillPhysicallyClosesAndCannotPublish()throws Exception {
        Path root=fixture();var access=new ManagedFileAccess(root);AtomicBoolean cancelled=new AtomicBoolean();
        try(var directory=access.pin(root,false);var io=new ManagedJournalIo(directory,1024,cancelled::get)){
            Path part=root.resolve("part");var channel=io.openNew(part,false);channel.write(ByteBuffer.wrap(new byte[]{1}));cancelled.set(true);
            var failure=assertThrows(ManagedFsException.class,channel::close);assertEquals(ManagedFileAccess.Code.CANCELLED,failure.code());assertFalse(channel.isOpen());assertEquals(0,io.diagnostics().liveChannels());assertEquals(0,io.diagnostics().retainedIdentities());assertThrows(ManagedFsException.class,()->io.moveClosed(part,root.resolve("target")));assertArrayEquals(new byte[]{1},Files.readAllBytes(part));
        }assertEquals(0,access.diagnostics().liveHandles());
    }
    @Test void closeFaultKeepsActualHandleAndRetriesWithoutRehashingClosedJavaChannel()throws Exception {
        Path root=fixture();AtomicBoolean armed=new AtomicBoolean();AtomicBoolean fail=new AtomicBoolean(true);
        var access=new ManagedFileAccess(root,(operation,path)->{if(operation==ManagedFileAccess.Operation.BEFORE_CLOSE&&path.endsWith("part")&&armed.get()&&fail.getAndSet(false))throw new IOException("native close fault");});
        try(var directory=access.pin(root,false);var io=new ManagedJournalIo(directory,1024,()->false)){
            var channel=io.openNew(root.resolve("part"),false);channel.write(ByteBuffer.wrap(new byte[]{1}));armed.set(true);
            var failure=assertThrows(ManagedFsException.class,channel::close);assertEquals(ManagedFileAccess.Code.CLOSE_UNCERTAIN,failure.code());assertEquals(1,access.diagnostics().uncertainHandles());assertEquals(1,io.diagnostics().liveChannels());assertThrows(ClosedChannelException.class,()->channel.write(ByteBuffer.wrap(new byte[]{2})));
            channel.close();assertFalse(channel.isOpen());assertEquals(0,access.diagnostics().uncertainHandles());assertEquals(1,io.diagnostics().retainedIdentities());io.moveClosed(root.resolve("part"),root.resolve("target"));assertArrayEquals(new byte[]{1},Files.readAllBytes(root.resolve("target")));
        }assertEquals(0,access.diagnostics().liveHandles());
    }
    @Test void channelAndClosedIdentityCapsAndOwnedPathAreStrict()throws Exception {
        Path root=fixture();var access=new ManagedFileAccess(root);
        try(var directory=access.pin(root,false);var io=new ManagedJournalIo(directory,2,()->false)){
            assertThrows(ManagedFsException.class,()->io.openNew(root.resolve("sub/leaf"),false));assertThrows(ManagedFsException.class,()->io.openNew(root.resolve("../outside"),false));
            var channels=new dev.expertpvp.replay.storage.EprjJournalIo.Channel[4];for(int i=0;i<4;i++)channels[i]=io.openNew(root.resolve("a"+i),false);
            assertEquals(ManagedFileAccess.Code.ADMISSION_LIMIT,assertThrows(ManagedFsException.class,()->io.openNew(root.resolve("fifth"),false)).code());
            assertEquals("FILE_LIMIT",assertThrows(dev.expertpvp.replay.storage.EprjException.class,()->channels[0].write(ByteBuffer.wrap(new byte[]{1,2,3}))).code());for(var channel:channels)channel.close();
            for(int i=0;i<4;i++)io.openNew(root.resolve("b"+i),false).close();assertEquals(8,io.diagnostics().retainedIdentities());assertThrows(ManagedFsException.class,()->io.openNew(root.resolve("ninth"),false));
        }assertEquals(0,access.diagnostics().liveHandles());
    }
    @Test void closeAttemptsEveryChannelWhenOneCloseFails()throws Exception {
        Path root=fixture();AtomicBoolean armed=new AtomicBoolean();AtomicBoolean fail=new AtomicBoolean(true);
        var access=new ManagedFileAccess(root,(operation,path)->{if(operation==ManagedFileAccess.Operation.BEFORE_CLOSE&&path.endsWith("first")&&armed.get()&&fail.getAndSet(false))throw new IOException("first close fault");});
        try(var directory=access.pin(root,false)){
            var io=new ManagedJournalIo(directory,1024,()->false);var first=io.openNew(root.resolve("first"),false);var second=io.openNew(root.resolve("second"),false);armed.set(true);assertThrows(IOException.class,io::close);
            assertTrue(first.isOpen());assertFalse(second.isOpen());assertEquals(1,io.diagnostics().liveChannels());io.close();assertFalse(first.isOpen());assertEquals(0,io.diagnostics().liveChannels());assertEquals(0,io.diagnostics().retainedIdentities());
        }assertEquals(0,access.diagnostics().liveHandles());
    }
    @Test void aggregateQuotaIncludesIndexAndRenamedJournalWithoutChargingReadsOrSeeks()throws Exception {
        Path root=fixture();var access=new ManagedFileAccess(root);
        try(var directory=access.pin(root,false);var io=new ManagedJournalIo(directory,10,()->false)){
            var journal=io.openNew(root.resolve("journal.part"),false);journal.write(ByteBuffer.wrap(new byte[8]));var index=io.openNew(root.resolve("index.part"),true);
            assertEquals("FILE_LIMIT",assertThrows(dev.expertpvp.replay.storage.EprjException.class,()->index.write(ByteBuffer.wrap(new byte[3]))).code());assertEquals(0,index.size());
            index.write(ByteBuffer.wrap(new byte[2]));assertEquals(10,io.diagnostics().ownedBytes());index.position(0);assertEquals(2,index.read(ByteBuffer.allocate(2)));assertEquals(10,io.diagnostics().ownedBytes());
            journal.close();io.moveClosed(root.resolve("journal.part"),root.resolve("journal.eprj"));assertEquals(10,io.diagnostics().ownedBytes());
            var manifest=io.openNew(root.resolve("manifest.staged"),false);assertEquals("FILE_LIMIT",assertThrows(dev.expertpvp.replay.storage.EprjException.class,()->manifest.write(ByteBuffer.wrap(new byte[1]))).code());
            index.truncate(1);assertEquals(9,io.diagnostics().ownedBytes());manifest.write(ByteBuffer.wrap(new byte[1]));assertEquals(10,io.diagnostics().ownedBytes());
            index.close();manifest.close();assertEquals(10,Files.size(root.resolve("journal.eprj"))+Files.size(root.resolve("index.part"))+Files.size(root.resolve("manifest.staged")));
        }assertEquals(0,access.diagnostics().liveHandles());
    }
}
