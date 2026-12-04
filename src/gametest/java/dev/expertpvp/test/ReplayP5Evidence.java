package dev.expertpvp.test;

import com.google.gson.*;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;

/** Fresh P5 artifacts only. Every matrix row starts NOT_RUN; native portions never upgrade unrelated gates. */
public final class ReplayP5Evidence {
    private static final Gson JSON=new GsonBuilder().setPrettyPrinting().serializeNulls().registerTypeHierarchyAdapter(Path.class,(JsonSerializer<Path>)(path,type,context)->new JsonPrimitive(path.toString())).create();
    public final Path directory;
    public final Map<String,Object> report=new LinkedHashMap<>(),measured=new LinkedHashMap<>();
    public final Map<String,Map<String,Object>> cases=new LinkedHashMap<>();
    private final List<Map<String,Object>> frames=new ArrayList<>();
    @FunctionalInterface public interface Task{void run()throws Exception;}
    public ReplayP5Evidence(){this("replay-p5");}
    public ReplayP5Evidence(String namespace){if(namespace==null||!namespace.matches("replay-p5[-a-z0-9]*"))throw new IllegalArgumentException("Closed P5 evidence namespace");directory=Path.of(System.getProperty("expertpvp.evidence","evidence")).resolve(namespace);for(String family:List.of("RET","SAFE"))for(int i=1;i<=(family.equals("RET")?12:9);i++){var row=new LinkedHashMap<String,Object>();row.put("status","NOT_RUN");row.put("reason","Complete assigned checks have not executed in this native actor");cases.put(String.format(Locale.ROOT,"%s-%02d",family,i),row);}report.put("stage","P5");report.put("status","NOT_RUN");report.put("startedUtc",Instant.now().toString());report.put("scenarios",cases);report.put("measured",measured);}
    public void run(String id,Task task){var row=Objects.requireNonNull(cases.get(id));long began=System.nanoTime();try{task.run();row.put("status","PASS");row.put("reason","Assigned actual native assertions passed; separate source/unit/transport/OS-race scopes remain explicit");}catch(Throwable failure){row.put("status","FAIL");row.put("reason",failure.toString());var stack=new java.io.StringWriter();failure.printStackTrace(new java.io.PrintWriter(stack));row.put("stack",stack.toString());}row.put("durationMs",(System.nanoTime()-began)/1e6);save();}
    public void shot(ClientGameTestContext ctx,String name)throws Exception{long begin=System.nanoTime();Path actual=ctx.takeScreenshot("p5-"+name);long end=System.nanoTime();Path destination=directory.resolve("screenshots/"+name+".png");Files.createDirectories(destination.getParent());Files.copy(actual,destination,StandardCopyOption.REPLACE_EXISTING);var image=javax.imageio.ImageIO.read(destination.toFile());ReplayP4Evidence.check(image!=null&&image.getWidth()>0,"Actual PNG decoding failed");frames.add(Map.of("file","screenshots/"+name+".png","captureBeginMonotonicNs",begin,"captureEndMonotonicNs",end,"width",image.getWidth(),"height",image.getHeight()));save();}
    public void finish(){report.put("finishedUtc",Instant.now().toString());report.put("status",report.containsKey("fatal")||cases.values().stream().anyMatch(row->"FAIL".equals(row.get("status")))?"FAIL":"PASS_EXECUTED_SUBSET");save();}
    public void save(){try{Files.createDirectories(directory);Files.writeString(directory.resolve("results.json"),JSON.toJson(report));Files.writeString(directory.resolve("frame-times.json"),JSON.toJson(frames));}catch(Exception failure){throw new IllegalStateException("Cannot preserve actual P5 evidence",failure);}}
}
