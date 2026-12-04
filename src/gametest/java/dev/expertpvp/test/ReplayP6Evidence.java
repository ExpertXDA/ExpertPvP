package dev.expertpvp.test;

import com.google.gson.*;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;

/** Actual P6 evidence; unexecuted rows remain NOT_RUN and supplemental checks are not matrix passes. */
public final class ReplayP6Evidence {
    private static final Gson JSON=new GsonBuilder().setPrettyPrinting().serializeNulls().registerTypeHierarchyAdapter(Path.class,(JsonSerializer<Path>)(path,type,context)->new JsonPrimitive(path.toString())).create();
    public final Path directory;public final Map<String,Object> report=new LinkedHashMap<>(),measured=new LinkedHashMap<>();
    public final Map<String,Map<String,Object>> cases=new LinkedHashMap<>();private final List<Map<String,Object>> frames=new ArrayList<>();
    @FunctionalInterface public interface Task {void run()throws Exception;}
    public ReplayP6Evidence(String namespace){
        if(namespace==null||!namespace.matches("replay-p6[-a-z0-9]*"))throw new IllegalArgumentException("Closed P6 evidence namespace");
        directory=Path.of(System.getProperty("expertpvp.evidence","evidence")).resolve(namespace);
        for(var family:Map.of("PERF",12,"COMP",7,"REL",7).entrySet())for(int n=1;n<=family.getValue();n++){var row=new LinkedHashMap<String,Object>();row.put("status","NOT_RUN");row.put("reason","Scenario has not executed in this actor");cases.put(String.format(Locale.ROOT,"%s-%02d",family.getKey(),n),row);}
        report.put("stage","P6");report.put("status","NOT_RUN");report.put("startedUtc",Instant.now().toString());report.put("scenarios",cases);report.put("measured",measured);
    }
    public void run(String id,Task task){var row=Objects.requireNonNull(cases.get(id));long start=System.nanoTime();try{task.run();row.put("status","PASS");row.put("reason","Assigned actual assertions passed; inspect explicit measurement and scope");}catch(Throwable failure){row.put("status","FAIL");row.put("reason",failure.toString());var stack=new java.io.StringWriter();failure.printStackTrace(new java.io.PrintWriter(stack));row.put("stack",stack.toString());}row.put("durationMs",(System.nanoTime()-start)/1e6);save();}
    public void shot(ClientGameTestContext ctx,String name)throws Exception{long begin=System.nanoTime();Path source=ctx.takeScreenshot("p6-"+name);long end=System.nanoTime();Path output=directory.resolve("screenshots/"+name+".png");Files.createDirectories(output.getParent());Files.copy(source,output,StandardCopyOption.REPLACE_EXISTING);var decoded=javax.imageio.ImageIO.read(output.toFile());ReplayP4Evidence.check(decoded!=null,"Actual screenshot cannot be decoded");frames.add(Map.of("file","screenshots/"+name+".png","captureBeginMonotonicNs",begin,"captureEndMonotonicNs",end,"width",decoded.getWidth(),"height",decoded.getHeight()));save();}
    public void finish(){report.put("finishedUtc",Instant.now().toString());report.put("status",report.containsKey("fatal")||cases.values().stream().anyMatch(row->"FAIL".equals(row.get("status")))?"FAIL":"PASS_EXECUTED_SUBSET");save();}
    public void save(){try{Files.createDirectories(directory);Files.writeString(directory.resolve("results.json"),JSON.toJson(report));Files.writeString(directory.resolve("frame-times.json"),JSON.toJson(frames));}catch(Exception failure){throw new IllegalStateException("Cannot preserve P6 evidence",failure);}}
}
