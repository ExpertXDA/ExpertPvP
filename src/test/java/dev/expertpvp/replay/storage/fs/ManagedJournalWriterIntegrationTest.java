package dev.expertpvp.replay.storage.fs;

import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.storage.*;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ManagedJournalWriterIntegrationTest {
    private static final String META="{\"gameVersion\":\"1.21.11\",\"modVersion\":\"0.3.0-alpha.1\",\"formatFeatures\":[\"payload-schema-1\"],\"dictionaryVersion\":1,\"capturePolicy\":\"CLIENT_OBSERVED_BOUNDED\",\"privacyFlags\":{\"recordChat\":false,\"recordTokens\":false,\"recordHiddenInventories\":false,\"uploadTelemetry\":false}}";
    private static Path fixture()throws IOException {org.junit.jupiter.api.Assumptions.assumeTrue(ManagedFileAccess.supported());return Files.createTempDirectory("expertpvp-p5-native-writer-");}
    private static void append(EprjJournalWriter writer)throws IOException {
        var epoch=new EpochBegin(1,"minecraft:overworld",-16,64,-16,Reason.MATCH_START,1L);
        writer.append(new Frame(0,0,FrameType.META,true,new Meta(META)));
        writer.append(new Frame(1,0,FrameType.EPOCH_BEGIN,true,new EventBatch(FrameType.EPOCH_BEGIN,List.of(new TimedEvent(new Stamp(0,1,1),epoch)))));
        writer.append(new Frame(2,0,FrameType.CHECKPOINT,true,new Checkpoint(new Stamp(0,1,1),epoch,1L,List.of(),List.of(),List.of(),List.of(),List.of())));
    }
    @Test void nativeWriterCommitPublishesVerifiedReadyThroughOnlyOwnedHandles()throws Exception {
        Path root=fixture();var access=new ManagedFileAccess(root);var budget=new ByteBudget(EprjLimits.DEFAULT.managedBytes());UUID id=UUID.randomUUID();Path target=root.resolve(id+".eprj");
        try(var directory=access.pin(root,false);var io=new ManagedJournalIo(directory,EprjLimits.DEFAULT.maxFileBytes(),()->false)){
            try(var writer=new EprjJournalWriter(target,new Header(id,123456789,774,1),EprjLimits.DEFAULT,EprjJournalWriter.FaultInjector.NONE,budget,io)){
                append(writer);assertEquals(EprjJournalWriter.Status.READY,writer.commit(Reason.MANUAL).status());
            }
            assertEquals(0,io.diagnostics().liveChannels());assertEquals(0,io.diagnostics().retainedIdentities());
            try(var held=directory.openRead(target.getFileName().toString());var reader=new EprjJournalReader(target,EprjLimits.DEFAULT,budget)){
                assertEquals("READY",reader.status().name());assertEquals(5,reader.frameCount());assertEquals(id,reader.header().recordingId());assertEquals(Files.size(target),((Footer)reader.readFrame(4).payload()).totalFileBytes());assertEquals(Files.size(target),held.identity(EprjLimits.DEFAULT.maxFileBytes(),()->false).size());
            }
            assertTrue(Files.readString(root.resolve(id+".json")).contains("\"READY\""));assertFalse(Files.exists(root.resolve(id+".eprj.part")));
        }
        assertEquals(0,budget.used());assertEquals(0,access.diagnostics().liveHandles());
    }
    @Test void nativeCloseFailureCannotPublishReadyManifestAndPendingHandleRemainsCharged()throws Exception {
        Path root=fixture();AtomicBoolean armed=new AtomicBoolean();AtomicBoolean fail=new AtomicBoolean(true);var access=new ManagedFileAccess(root,(operation,path)->{if(operation==ManagedFileAccess.Operation.BEFORE_CLOSE&&path.toString().endsWith(".eprj.part")&&armed.get()&&fail.getAndSet(false))throw new IOException("own native close failure");});
        var budget=new ByteBudget(EprjLimits.DEFAULT.managedBytes());UUID id=UUID.randomUUID();Path target=root.resolve(id+".eprj");
        try(var directory=access.pin(root,false);var io=new ManagedJournalIo(directory,EprjLimits.DEFAULT.maxFileBytes(),()->false)){
            try(var writer=new EprjJournalWriter(target,new Header(id,123456789,774,1),EprjLimits.DEFAULT,EprjJournalWriter.FaultInjector.NONE,budget,io)){
                append(writer);armed.set(true);assertThrows(IOException.class,()->writer.commit(Reason.MANUAL));assertEquals(EprjJournalWriter.Status.IO_FAILED,writer.status());assertFalse(Files.exists(root.resolve(id+".json")));assertFalse(Files.exists(target));
            }
            io.close();assertEquals(0,io.diagnostics().liveChannels());
        }
        assertEquals(0,budget.used());assertEquals(0,access.diagnostics().liveHandles());assertTrue(Files.exists(root.resolve(id+".eprj.part")));
    }
    @Test void aggregateIndexPressureMapsToQuotaReachedAndPreservesUnpublishedPrefix()throws Exception {
        Path root=fixture();var access=new ManagedFileAccess(root);var budget=new ByteBudget(EprjLimits.DEFAULT.managedBytes());UUID id=UUID.randomUUID();Path target=root.resolve(id+".eprj");
        try(var directory=access.pin(root,false);var io=new ManagedJournalIo(directory,600,()->false)){
            try(var writer=new EprjJournalWriter(target,new Header(id,123456789,774,1),EprjLimits.DEFAULT,EprjJournalWriter.FaultInjector.NONE,budget,io)){
                append(writer);var failure=assertThrows(EprjException.class,()->writer.commit(Reason.MANUAL));assertEquals("FILE_LIMIT",failure.code());assertEquals(EprjJournalWriter.Status.QUOTA_REACHED,writer.status());assertFalse(Files.exists(root.resolve(id+".json")));assertFalse(Files.exists(target));assertTrue(io.diagnostics().ownedBytes()<=600);
            }
        }
        assertEquals(0,budget.used());assertEquals(0,access.diagnostics().liveHandles());assertTrue(Files.exists(root.resolve(id+".eprj.part")));assertTrue(Files.exists(root.resolve(id+".idx.part")));
    }
    @Test void manifestPressureAfterPhysicalMovesStillCannotPublishReady()throws Exception {
        Path root=fixture();var access=new ManagedFileAccess(root);var budget=new ByteBudget(EprjLimits.DEFAULT.managedBytes());UUID id=UUID.randomUUID();Path target=root.resolve(id+".eprj");
        try(var directory=access.pin(root,false);var io=new ManagedJournalIo(directory,700,()->false)){
            try(var writer=new EprjJournalWriter(target,new Header(id,123456789,774,1),EprjLimits.DEFAULT,EprjJournalWriter.FaultInjector.NONE,budget,io)){
                append(writer);var failure=assertThrows(EprjException.class,()->writer.commit(Reason.MANUAL));assertEquals("FILE_LIMIT",failure.code());assertEquals(EprjJournalWriter.Status.QUOTA_REACHED,writer.status());assertFalse(Files.exists(root.resolve(id+".json")));assertTrue(Files.exists(target));assertTrue(Files.exists(root.resolve(id+".idx")));assertTrue(io.diagnostics().ownedBytes()<=700);
            }
        }
        assertEquals(0,budget.used());assertEquals(0,access.diagnostics().liveHandles());
        try(var files=Files.list(root)){assertTrue(files.filter(Files::isRegularFile).mapToLong(path->{try{return Files.size(path);}catch(IOException failure){throw new java.io.UncheckedIOException(failure);}}).sum()<=700);}
    }
}
