package dev.expertpvp.replay.independent.p5;

import com.google.gson.*;
import dev.expertpvp.replay.storage.*;
import dev.expertpvp.replay.storage.fs.*;
import dev.expertpvp.replay.storage.library.*;
import dev.expertpvp.replay.storage.library.StorageModel.*;
import org.junit.jupiter.api.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

/** Genuine crash/discovery/recovery proof on owned QA trees. No power-cut/directory-fsync or UI claim. */
final class IndependentP5ManagedKillTest {
    private static final Gson JSON=new GsonBuilder().setPrettyPrinting().create();
    @Test @Timeout(120) void fifteenActualManagedChildKillBoundariesKeepOwnedIntentAndOriginalTruth()throws Exception{
        Assumptions.assumeTrue(ManagedFileAccess.supported(),"Actual Windows managed storage fixture");
        Path base=Path.of(System.getProperty("expertpvp.p5IndependentOut","build/test-evidence/p5-independent")).toAbsolutePath().normalize();Files.createDirectories(base);Path run=Files.createDirectory(base.resolve("managed-child-kills-"+UUID.randomUUID()));var observations=new ArrayList<Map<String,Object>>();
        for(var phase:P5ManagedCrashProbe.Phase.values())observations.add(kill(run,phase));
        var report=new LinkedHashMap<String,Object>();report.put("status","PASS_MANAGED_CHILD_KILL_AND_RECOVERY");report.put("createdUtc",Instant.now().toString());report.put("scope","15 actual abruptly terminated owned JVMs using ReplayStorageService persistent intent and ManagedJournalIo; separate recovered copies preserve original exact bytes. Native UI, arbitrary mid-write, disk power-loss and directory-fsync are not inferred.");report.put("observations",observations);Files.writeString(run.resolve("results.json"),JSON.toJson(report),StandardOpenOption.CREATE_NEW);
    }
    private Map<String,Object> kill(Path run,P5ManagedCrashProbe.Phase phase)throws Exception{
        Path owned=Files.createDirectory(run.resolve(phase.name().toLowerCase(Locale.ROOT)));UUID nonce=UUID.randomUUID();Files.writeString(owned.resolve("qa-owner.json"),JSON.toJson(Map.of("nonce",nonce.toString(),"root",owned.toString())),StandardOpenOption.CREATE_NEW);
        var classpath=new LinkedHashSet<String>();for(Class<?> type:new Class<?>[]{P5ManagedCrashProbe.class,ReplayStorageService.class,Gson.class,com.sun.jna.Pointer.class})classpath.add(Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toString());
        Path log=owned.resolve("child.log");Process child=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java.exe").toString(),"-Xmx128m","-cp",String.join(java.io.File.pathSeparator,classpath),P5ManagedCrashProbe.class.getName(),owned.toString(),nonce.toString(),phase.name()).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        JsonObject barrier;
        try{long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(15);Path marker=owned.resolve("barrier.json");while(!Files.isRegularFile(marker)&&child.isAlive()&&System.nanoTime()<deadline)Thread.sleep(5);
            assertTrue(Files.isRegularFile(marker),()->"Managed child did not reach "+phase+": "+read(log));barrier=JsonParser.parseString(Files.readString(marker)).getAsJsonObject();assertEquals(nonce.toString(),barrier.get("nonce").getAsString());assertEquals(child.pid(),barrier.get("pid").getAsLong());assertEquals(phase.name(),barrier.get("phase").getAsString());assertTrue(child.isAlive());child.destroyForcibly();assertTrue(child.waitFor(5,TimeUnit.SECONDS));assertNotEquals(0,child.exitValue());
        }finally{if(child.isAlive()){child.destroyForcibly();child.waitFor(5,TimeUnit.SECONDS);}}
        Path replays=owned.resolve("replays"),journal=replays.resolve("temp").resolve(P5ManagedCrashProbe.RECORDING+".eprj"),part=journal.resolveSibling(P5ManagedCrashProbe.RECORDING+".eprj.part");
        Path physical=Files.isRegularFile(journal)?journal:part;String originalSha=Files.isRegularFile(physical)?sha(physical):null;
        var row=new LinkedHashMap<String,Object>();row.put("phase",phase.name());row.put("pid",child.pid());row.put("barrier",barrier);row.put("actualForceKill",true);row.put("originalFile",Files.isRegularFile(physical)?replays.relativize(physical).toString():null);row.put("originalSha256",originalSha);
        var service=new ReplayStorageService(replays,new ByteBudget(EprjLimits.DEFAULT.managedBytes()));
        try{
            int discovered=await(service.discover());row.put("newProcessDiscovered",discovered);
            if(phase==P5ManagedCrashProbe.Phase.BEFORE_STORAGE_INTENT){var missing=assertThrows(ExecutionException.class,()->await(service.getView(P5ManagedCrashProbe.SOURCE)));assertInstanceOf(ReplayStorageService.StorageException.class,missing.getCause());assertEquals(Code.NOT_FOUND,((ReplayStorageService.StorageException)missing.getCause()).code());row.put("ownedViewExists",false);}
            else try(var snapshot=await(service.getView(P5ManagedCrashProbe.SOURCE))){
                assertEquals(List.of(P5ManagedCrashProbe.RECORDING),snapshot.value().recordings());assertEquals(List.of(P5ManagedCrashProbe.SOURCE),snapshot.value().sourceMatches());row.put("ownedViewExists",true);var recording=snapshot.recordings().getFirst();row.put("publication",recording.publication().name());
                if(phase==P5ManagedCrashProbe.Phase.AFTER_PUBLISHED_COMMIT){assertEquals(Publication.READY,recording.publication());assertEquals(0,discovered);}
                else{assertEquals(Publication.RECOVERY_CANDIDATE,recording.publication());assertEquals(1,discovered);}
                EprjJournalReader.PrefixScan prefix=null;if(Files.isRegularFile(physical)&&Files.size(physical)>=64)try{prefix=EprjJournalReader.scanPrefix(physical,EprjLimits.DEFAULT);}catch(EprjException invalid){row.put("unusablePrefix",invalid.code());}
                if(prefix!=null)row.put("physicalPrefix",prefix);
                if(phase!=P5ManagedCrashProbe.Phase.AFTER_PUBLISHED_COMMIT&&prefix!=null&&prefix.frameCount()>=1){
                    var recovered=await(service.recover(recording.id(),recording.revision()));assertEquals(Code.OK,recovered.code());assertEquals(originalSha,sha(physical),"Recovery mutated the actually force-killed source");
                    try(var recoveredView=await(service.getView(recovered.viewId()))){var copy=recoveredView.recordings().getFirst();assertNotEquals(recording.id(),copy.id());assertEquals(Publication.RECOVERED_PARTIAL,copy.publication());var read=await(service.acquireRead(copy.id()));
                        try(var reader=new EprjJournalReader(read.path(),EprjLimits.DEFAULT)){assertEquals(EprjJournalReader.Status.RECOVERABLE,reader.status());assertFalse(reader.prefixScan().complete());assertEquals(Files.size(read.path()),reader.prefixScan().validEndOffset());assertEquals(copy.id(),reader.header().recordingId());row.put("recoveredRecording",copy.id().toString());row.put("recoveredSha256",sha(read.path()));}
                        finally{read.close();await(read.closedFuture());}
                    }
                }
            }
            if(originalSha!=null)assertEquals(originalSha,sha(physical),"Discovery changed a preserved original");
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);while(true){var state=service.diagnostics();if(state.active()==0&&state.queued()==0&&state.retirements()==0&&state.permits()==0&&state.nativeHandles()==0)break;if(System.nanoTime()>=deadline)fail("Managed kill fixture leaked ownership: "+state);Thread.sleep(5);}
        }finally{service.close();}
        var hashes=new TreeMap<String,Object>();try(var tree=Files.walk(replays)){for(Path path:tree.filter(p->Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS)).toList())hashes.put(replays.relativize(path).toString(),Map.of("bytes",Files.size(path),"sha256",sha(path)));}row.put("ownedTreeAfterRestart",hashes);Files.writeString(owned.resolve("observation.json"),JSON.toJson(row),StandardOpenOption.CREATE_NEW);return row;
    }
    private static <T>T await(CompletableFuture<T> future)throws Exception{return future.get(10,TimeUnit.SECONDS);}
    private static String read(Path path){try{return Files.readString(path);}catch(Exception ignored){return "No child output";}}
    private static String sha(Path path)throws Exception{try(var input=Files.newInputStream(path)){return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input.readAllBytes()));}}
}
