package dev.expertpvp.replay.storage;

import dev.expertpvp.replay.model.EprjModel.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;

final class JournalDurabilityTest {
    @TempDir Path directory;
    private Header header(){return new Header(UUID.randomUUID(),123456789L,774,1);}
    private static void fixture(EprjJournalWriter writer)throws IOException{
        EpochBegin epoch=new EpochBegin(1,"minecraft:overworld",-16,64,-16,Reason.MATCH_START,1L);
        writer.append(new Frame(0,0,FrameType.META,true,new Meta(CodecBoundsTest.META)));
        writer.append(new Frame(1,0,FrameType.EPOCH_BEGIN,true,new EventBatch(FrameType.EPOCH_BEGIN,List.of(new TimedEvent(new Stamp(0,1,1),epoch)))));
        writer.append(new Frame(2,0,FrameType.CHECKPOINT,true,new Checkpoint(new Stamp(0,1,1),epoch,1L,List.of(),List.of(),List.of(),List.of(),List.of())));
    }
    private Path committed(String name)throws Exception{Path path=directory.resolve(name+".eprj");try(var writer=new EprjJournalWriter(path,header(),EprjLimits.DEFAULT)){fixture(writer);assertEquals(EprjJournalWriter.Status.READY,writer.commit(Reason.MANUAL).status());}return path;}
    @Test void commitHasVerifiedFooterAndSharedReservationsAreReleased()throws Exception{
        ByteBudget budget=new ByteBudget(EprjLimits.DEFAULT.managedBytes());Path path=directory.resolve("ready.eprj");
        try(var writer=new EprjJournalWriter(path,header(),EprjLimits.DEFAULT,EprjJournalWriter.FaultInjector.NONE,budget)){fixture(writer);var result=writer.commit(Reason.MANUAL);assertEquals(5,result.frames());assertEquals(1,result.events());assertEquals(Files.size(path),result.bytes());assertTrue(Files.readString(result.manifest()).contains("\"READY\""));}
        assertEquals(0,budget.used());
        try(var reader=new EprjJournalReader(path,EprjLimits.DEFAULT,budget)){assertEquals("READY",reader.status().name());assertEquals(5,reader.frameCount());Footer footer=(Footer)reader.readFrame(4).payload();assertEquals(Files.size(path),footer.totalFileBytes());assertEquals(4,footer.lastFrameSeq());assertEquals(5,footer.totalFrames());}
        assertEquals(0,budget.used());
    }
    @Test void injectedIoOperationsNeverPublishReadyAndPreserveExistingCommit()throws Exception{
        Path original=committed("original");byte[] originalBytes=Files.readAllBytes(original);
        assertThrows(IOException.class,()->new EprjJournalWriter(original,header(),EprjLimits.DEFAULT));
        Path open=directory.resolve("open_failure.eprj");assertThrows(IOException.class,()->new EprjJournalWriter(open,header(),EprjLimits.DEFAULT,(operation,path)->{if(operation==EprjJournalWriter.Operation.OPEN)throw new IOException("injected OPEN");}));
        for(var operation:EprjJournalWriter.Operation.values())if(operation!=EprjJournalWriter.Operation.OPEN){
            AtomicBoolean armed=new AtomicBoolean();Path candidate=directory.resolve("failed_"+operation.name()+".eprj");
            try(var writer=new EprjJournalWriter(candidate,header(),EprjLimits.DEFAULT,(op,path)->{if(armed.get()&&op==operation)throw new IOException("injected "+operation);})){
                fixture(writer);armed.set(true);assertThrows(IOException.class,()->writer.commit(Reason.MANUAL),operation.name());
                assertEquals(EprjJournalWriter.Status.IO_FAILED,writer.status(),operation.name());assertFalse(Files.exists(writer.manifestPath()),operation.name());
            }
            assertArrayEquals(originalBytes,Files.readAllBytes(original));
        }
    }
    @Test void everyTruncatedOffsetHasBoundedValidPrefixAndRecoveryKeepsOriginal()throws Exception{
        Path ready=committed("source");byte[] bytes=Files.readAllBytes(ready);Path broken=directory.resolve("truncated.eprj.part");
        ByteBudget shared=new ByteBudget(EprjLimits.DEFAULT.managedBytes());
        for(int cut=0;cut<bytes.length;cut++){Files.write(broken,Arrays.copyOf(bytes,cut));if(cut<64)assertThrows(EprjException.class,()->EprjJournalReader.scanPrefix(broken,EprjLimits.DEFAULT,shared));else{var prefix=EprjJournalReader.scanPrefix(broken,EprjLimits.DEFAULT,shared);assertFalse(prefix.complete(),"cut="+cut);assertTrue(prefix.validEndOffset()<=cut);assertTrue(prefix.eventCount()<=1);}assertEquals(0,shared.used(),"cut="+cut);}
        Files.write(broken,Arrays.copyOf(bytes,bytes.length-7));byte[] before=Files.readAllBytes(broken);Path recoveredRoot=Files.createDirectory(directory.resolve("recovered"));
        var recovered=EprjRecovery.recover(broken,recoveredRoot,EprjLimits.DEFAULT,shared);assertEquals(EprjRecovery.Status.RECOVERED_PARTIAL,recovered.status());assertArrayEquals(before,Files.readAllBytes(broken));assertTrue(Files.readString(recovered.manifest()).contains("RECOVERED_PARTIAL"));
        var prefix=EprjJournalReader.scanPrefix(recovered.recoveredJournal(),EprjLimits.DEFAULT,shared);assertFalse(prefix.complete());assertEquals(Files.size(recovered.recoveredJournal()),prefix.validEndOffset());assertEquals(0,shared.used());
    }
    @Test void unpublishedCompletePartIsRecoveredAsPartialWithNewIdentity()throws Exception{
        Path ready=committed("complete");Path part=directory.resolve("unpublished.eprj.part");Files.copy(ready,part);Header original;try(var reader=new EprjJournalReader(part,EprjLimits.DEFAULT)){original=reader.header();}
        Path recoveredRoot=Files.createDirectory(directory.resolve("complete_recovery"));var recovered=EprjRecovery.recover(part,recoveredRoot,EprjLimits.DEFAULT);
        try(var reader=new EprjJournalReader(recovered.recoveredJournal(),EprjLimits.DEFAULT)){assertNotEquals(original.recordingId(),reader.header().recordingId());assertEquals("RECOVERABLE",reader.status().name());}
        assertArrayEquals(Files.readAllBytes(ready),Files.readAllBytes(part));
    }
    @Test void idleCheckpointAdvancesGeneratedIndexAndFooterTime()throws Exception{
        Path path=directory.resolve("idle_checkpoint.eprj");
        try(var writer=new EprjJournalWriter(path,header(),EprjLimits.DEFAULT)){
            fixture(writer);EpochBegin epoch=new EpochBegin(1,"minecraft:overworld",-16,64,-16,Reason.MATCH_START,1L);
            writer.append(new Frame(3,0,FrameType.CHECKPOINT,true,new Checkpoint(new Stamp(5000,1,100),epoch,1L,List.of(),List.of(),List.of(),List.of(),List.of())));
            writer.commit(Reason.MANUAL);
        }
        try(var reader=new EprjJournalReader(path,EprjLimits.DEFAULT)){assertEquals(5000,reader.readFrame(reader.frameCount()-1).baseTimeUs());assertEquals(5000,reader.readFrame(reader.frameCount()-2).baseTimeUs());}
    }
}
