package dev.expertpvp.replay.independent.p5;

import com.google.gson.*;
import dev.expertpvp.replay.storage.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

/** Actual child termination at precise existing P1 hooks. P5's21 catalog/UI/security cases remain separate. */
final class IndependentP5WriterKillHarnessTest {
    private static final Gson JSON=new GsonBuilder().setPrettyPrinting().create();

    @Test @Timeout(90) void actualChildKillsExposeBeforeOperationBoundariesWithoutFalseReadyCatalog()throws Exception{
        Path base=Path.of(System.getProperty("expertpvp.p5IndependentOut","build/test-evidence/p5-independent")).toAbsolutePath().normalize();
        Files.createDirectories(base);Path run=Files.createDirectory(base.resolve("writer-child-kills-"+UUID.randomUUID()));
        var rows=new ArrayList<Map<String,Object>>();
        for(var phase:P5WriterCrashProbe.Phase.values())rows.add(kill(run,phase));
        var report=new LinkedHashMap<String,Object>();report.put("status","PASS_CHILD_KILL_HARNESS_ONLY");report.put("createdUtc",Instant.now().toString());
        report.put("scope","13actual force-killed child JVMs at existing P1 BEFORE hooks or post-commit barrier. No P5 facade ownership/recovery UI/Windows race acceptance inferred; no power-cut claim.");
        report.put("p5MatrixStatus","ALL21_NOT_RUN_UNTIL_FACADE_AND_NATIVE_CHECKS");report.put("observations",rows);
        Files.writeString(run.resolve("results.json"),JSON.toJson(report),StandardOpenOption.CREATE_NEW);
    }

    private Map<String,Object> kill(Path run,P5WriterCrashProbe.Phase phase)throws Exception{
        UUID nonce=UUID.randomUUID();Path root=Files.createDirectory(run.resolve(phase.name().toLowerCase(Locale.ROOT)));
        Files.writeString(root.resolve("qa-owner.json"),JSON.toJson(Map.of("nonce",nonce.toString(),"root",root.toString())),StandardOpenOption.CREATE_NEW);
        Path log=root.resolve("child.log");String executable=System.getProperty("os.name").startsWith("Windows")?"java.exe":"java";
        List<String> command=List.of(Path.of(System.getProperty("java.home"),"bin",executable).toString(),"-Xmx96m","-XX:+ExitOnOutOfMemoryError","-cp",classpath(),P5WriterCrashProbe.class.getName(),root.toString(),nonce.toString(),phase.name());
        Process child=new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        JsonObject barrier=null;long began=System.nanoTime();
        try{
            long deadline=began+TimeUnit.SECONDS.toNanos(12);Path marker=root.resolve("barrier.json");
            while(!Files.isRegularFile(marker)&&child.isAlive()&&System.nanoTime()<deadline)Thread.sleep(10);
            assertTrue(Files.isRegularFile(marker),()->"Child never reached "+phase+": "+read(log));
            assertTrue(Files.size(marker)<=16384,"Barrier protocol cap");barrier=JsonParser.parseString(Files.readString(marker)).getAsJsonObject();
            assertEquals(nonce.toString(),barrier.get("nonce").getAsString());assertEquals(child.pid(),barrier.get("pid").getAsLong());assertEquals(phase.name(),barrier.get("phase").getAsString());
            assertTrue(child.isAlive(),"Child exited instead of remaining parked at the exact IO boundary");
            child.destroyForcibly();assertTrue(child.waitFor(5,TimeUnit.SECONDS),"Owned child did not terminate");assertNotEquals(0,child.exitValue(),"Expected actual abrupt child termination");
        }finally{
            if(child.isAlive()){child.destroyForcibly();child.waitFor(5,TimeUnit.SECONDS);}
        }
        Path target=root.resolve(P5WriterCrashProbe.RECORDING+".eprj"),part=target.resolveSibling(target.getFileName()+".part");
        Path manifest=root.resolve(P5WriterCrashProbe.RECORDING+".json"),index=root.resolve(P5WriterCrashProbe.RECORDING+".idx");
        boolean renamed=phase.ordinal()>=P5WriterCrashProbe.Phase.BEFORE_RENAME_INDEX.ordinal();
        assertEquals(renamed,Files.isRegularFile(target));assertEquals(phase!=P5WriterCrashProbe.Phase.BEFORE_OPEN_JOURNAL&&!renamed,Files.isRegularFile(part));
        assertEquals(phase==P5WriterCrashProbe.Phase.AFTER_PUBLISHED_COMMIT,Files.isRegularFile(manifest),"Only completed publication may have a READY manifest");
        assertEquals(phase.ordinal()>=P5WriterCrashProbe.Phase.BEFORE_MANIFEST_BEGIN.ordinal(),Files.isRegularFile(index));
        var row=new LinkedHashMap<String,Object>();row.put("phase",phase.name());row.put("command",command);row.put("barrier",barrier);row.put("childPid",child.pid());row.put("actualForceKill",true);row.put("exitCode",child.exitValue());row.put("elapsedMs",(System.nanoTime()-began)/1e6);
        row.put("journalExists",Files.isRegularFile(target));row.put("partExists",Files.isRegularFile(part));row.put("manifestExists",Files.isRegularFile(manifest));
        Path physical=renamed?target:part;
        if(Files.isRegularFile(physical)&&Files.size(physical)>=64){
            var prefix=EprjJournalReader.scanPrefix(physical,EprjLimits.DEFAULT,new ByteBudget(EprjLimits.DEFAULT.managedBytes()));
            row.put("prefixFrames",prefix.frameCount());row.put("physicalComplete",prefix.complete());row.put("validEnd",prefix.validEndOffset());
            assertEquals(phase.ordinal()>=P5WriterCrashProbe.Phase.BEFORE_FORCE_JOURNAL.ordinal(),prefix.complete(),"Physical footer completeness differs from publication state");
            assertEquals(Files.size(physical),prefix.validEndOffset(),"Exact BEFORE barrier should leave complete frames, no fabricated mid-write claim");
        }
        var tree=new TreeMap<String,Object>();
        try(var files=Files.list(root)){for(Path path:files.toList())if(Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS))tree.put(path.getFileName().toString(),Map.of("bytes",Files.size(path),"sha256",sha(path)));}
        row.put("fileTree",tree);Files.writeString(root.resolve("observation.json"),JSON.toJson(row),StandardOpenOption.CREATE_NEW);return row;
    }

    private static String classpath()throws Exception{
        var paths=new LinkedHashSet<String>();for(Class<?> type:new Class<?>[]{P5WriterCrashProbe.class,EprjJournalWriter.class,Gson.class})paths.add(Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toString());
        return String.join(java.io.File.pathSeparator,paths);
    }
    private static String read(Path path){try{return Files.readString(path);}catch(Exception ignored){return "No child log";}}
    private static String sha(Path path)throws Exception{try(var input=Files.newInputStream(path)){return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input.readAllBytes()));}}
}
