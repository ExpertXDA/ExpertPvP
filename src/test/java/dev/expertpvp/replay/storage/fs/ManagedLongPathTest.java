package dev.expertpvp.replay.storage.fs;

import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.storage.*;
import dev.expertpvp.replay.storage.library.*;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.*;
import static org.junit.jupiter.api.Assertions.*;

/** Actual extended local-drive Win32 calls; no path shortening, registry/OS-policy change or UNC fallback. */
@Timeout(30)
class ManagedLongPathTest {
    @TempDir(cleanup=CleanupMode.NEVER) Path fixture;
    private static final String META="{\"gameVersion\":\"1.21.11\",\"modVersion\":\"0.3.0-alpha.1\",\"formatFeatures\":[\"payload-schema-1\"],\"dictionaryVersion\":1,\"capturePolicy\":\"CLIENT_OBSERVED_BOUNDED\",\"privacyFlags\":{\"recordChat\":false,\"recordTokens\":false,\"recordHiddenInventories\":false,\"uploadTelemetry\":false}}";
    private Path deep(String leaf){Assumptions.assumeTrue(ManagedFileAccess.supported());Path path=fixture.resolve("alpha-"+"a".repeat(75)).resolve("unicode-данные-"+"b".repeat(65)).resolve("spaces retained "+"c".repeat(65)).resolve(leaf);assertTrue(path.toString().length()>300);System.out.println("LONG_PATH_ROOT="+path);System.out.println("LONG_PATH_LENGTH="+path.toString().length());return path;}
    private static String sha(Path path)throws Exception{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)));}
    private static <T>T get(CompletableFuture<T> value)throws Exception{return value.get(15,TimeUnit.SECONDS);}
    private static void append(EprjJournalWriter writer)throws IOException{var epoch=new EpochBegin(1,"minecraft:overworld",0,64,0,Reason.MANUAL,null);writer.append(new Frame(0,0,FrameType.META,true,new Meta(META)));writer.append(new Frame(1,0,FrameType.EPOCH_BEGIN,true,new EventBatch(FrameType.EPOCH_BEGIN,List.of(new TimedEvent(new Stamp(0,1,1),epoch)))));writer.append(new Frame(2,0,FrameType.CHECKPOINT,true,new Checkpoint(new Stamp(0,1,1),epoch,null,List.of(),List.of(),List.of(),List.of(),List.of())));}
    @Test void actualLongCreateReadHashNonReplacingMoveAndSameHandleDeletePreserveOutsideSentinel()throws Exception {
        Path root=deep("native-root");Path sentinel=fixture.resolve("outside-sentinel.txt");Files.writeString(sentinel,"OWN OUTSIDE SENTINEL");String outside=sha(sentinel);var access=new ManagedFileAccess(root);
        try(var temp=access.pin(root.resolve("temp"),true);var saved=access.pin(root.resolve("saved"),true)){
            byte[] bytes=new byte[170003];for(int i=0;i<bytes.length;i++)bytes[i]=(byte)(i*31);FileIdentity identity;
            try(var file=temp.createNew("данные.bin")){ByteBuffer data=ByteBuffer.wrap(bytes);while(data.hasRemaining())file.channel().write(data);file.force();identity=file.identity(bytes.length,()->false);assertEquals("5ded86968b185ce9be396e1c7db08bf2214d146fb8f483814c22c8099b0d3c13",identity.sha256());assertTrue(identity.finalPath().startsWith("\\\\?\\Volume{"));assertTrue(identity.finalPath().endsWith("\\temp\\данные.bin"));}
            try(var file=temp.openRead("данные.bin")){var read=ByteBuffer.allocate(64);assertEquals(64,file.channel().read(read));assertArrayEquals(Arrays.copyOf(bytes,64),read.array());assertTrue(identity.matches(file.identity(bytes.length,()->false)));}
            var moved=temp.move("данные.bin",saved,"renamed.bin",identity,null);assertTrue(moved.confirmed());assertTrue(identity.sameObject(moved.identity()));assertEquals(identity.volumeSerial(),moved.identity().volumeSerial());assertTrue(temp.absent("данные.bin"));
            FileIdentity existing;try(var file=saved.createNew("existing.bin")){file.channel().write(ByteBuffer.wrap(new byte[]{9,8,7}));file.force();existing=file.identity(3,()->false);}
            assertThrows(IOException.class,()->saved.move("renamed.bin",saved,"existing.bin",moved.identity(),null));assertTrue(existing.matches(saved.identity("existing.bin",3,()->false)));assertTrue(moved.identity().matches(saved.identity("renamed.bin",bytes.length,()->false)));
            assertTrue(saved.delete("renamed.bin",moved.identity(),bytes.length,()->false).deleted());assertTrue(saved.absent("renamed.bin"));assertTrue(saved.delete("existing.bin",existing,3,()->false).deleted());
        }
        assertEquals(0,access.diagnostics().liveHandles());assertEquals(outside,sha(sentinel));
    }
    @Test void actualDeepManagedWriterCatalogReadSaveAndExplicitDeleteUseExtendedApiInputs()throws Exception {
        Path root=deep("managed-service-root");Path sentinel=fixture.resolve("outside-service-sentinel.txt");Files.writeString(sentinel,"OUTSIDE SERVICE SENTINEL");String outside=sha(sentinel);var budget=new ByteBudget(EprjLimits.DEFAULT.managedBytes());var access=new ManagedFileAccess(root);var service=new ReplayStorageService(root,budget,java.time.Clock.systemUTC(),access,new StorageLeaseRegistry());UUID id=UUID.randomUUID(),source=UUID.randomUUID();
        System.out.println("LONG_CATALOG_LEAF_LENGTH="+root.resolve("catalog").resolve(id.toString()).resolve("00000000000000000001.json").toString().length());
        try{
            var permit=get(service.beginWrite(id,source,1024*1024));try(var writer=new EprjJournalWriter(permit.path(),new Header(id,1,774,1),EprjLimits.DEFAULT,EprjJournalWriter.FaultInjector.NONE,budget,permit.createJournalIo())){append(writer);assertEquals(EprjJournalWriter.Status.READY,writer.commit(Reason.MANUAL).status());}
            get(service.publishWrite(permit,new ReplayStorageService.ClosedSegment(Reason.MANUAL)));permit.close();get(permit.closedFuture());var read=get(service.acquireRead(id));String expected=sha(read.path());try(var reader=new EprjJournalReader(read.path(),EprjLimits.DEFAULT,budget)){assertEquals(EprjJournalReader.Status.READY,reader.status());assertEquals(id,reader.header().recordingId());}read.close();get(read.closedFuture());long revision;try(var view=get(service.getView(source))){revision=view.value().revision();}
            assertEquals(StorageModel.Code.SAVED,get(service.save(source,revision)).code());Path saved=root.resolve("saved").resolve(id+".eprj");assertEquals(expected,sha(saved));try(var view=get(service.getView(source))){revision=view.value().revision();}
            assertEquals(StorageModel.Code.DELETED,get(service.delete(source,revision)).code());assertFalse(Files.exists(saved));assertEquals(outside,sha(sentinel));
        }finally{service.close();long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);while(service.diagnostics().active()!=0||service.diagnostics().queued()!=0||service.diagnostics().permits()!=0||budget.used()!=0){if(System.nanoTime()>end)throw new AssertionError("Deep service retirement timed out: "+service.diagnostics());Thread.sleep(2);}}
        assertEquals(0,access.diagnostics().liveHandles());assertEquals(0,budget.used());
    }
}
