package dev.expertpvp.test;

import com.google.gson.*;
import dev.expertpvp.appearance.ControlRect;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.mixin.client.gametest.input.KeyboardHandlerAccessor;
import net.minecraft.client.input.KeyEvent;
import org.lwjgl.glfw.GLFW;
import javax.imageio.ImageIO;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;

/** Run-scoped actual evidence and Fabric input utilities. It never upgrades pending cases from source/build checks. */
public final class ReplayP4Evidence {
    private static final Gson JSON=new GsonBuilder().setPrettyPrinting()
        .registerTypeHierarchyAdapter(Path.class,(JsonSerializer<Path>)(path,type,context)->new JsonPrimitive(path.toString())).create();
    public final Path directory;
    public final Map<String,Object> report=new LinkedHashMap<>(), measured=new LinkedHashMap<>();
    public final Map<String,Map<String,Object>> cases=new LinkedHashMap<>();
    public final List<Map<String,Object>> frames=new ArrayList<>();
    public final List<String> artifacts=new ArrayList<>();
    @FunctionalInterface public interface Task { void run() throws Exception; }

    public ReplayP4Evidence(String name) {
        if(!name.matches("replay-p4[a-z0-9-]*"))throw new IllegalArgumentException("P4 evidence namespace");
        directory=Path.of(System.getProperty("expertpvp.evidence","evidence")).resolve(name);
        for(String family:List.of("FIRST","THEME","UI","VIEW")){
            int count=switch(family){case "FIRST"->9;case "THEME","VIEW"->15;default->12;};
            for(int i=1;i<=count;i++){
                var row=new LinkedHashMap<String,Object>();
                row.put("status","NOT_RUN");row.put("reason","Actual complete case checks not executed in this entrypoint");
                cases.put(String.format(Locale.ROOT,"%s-%02d",family,i),row);
            }
        }
        report.put("stage","P4");report.put("status","NOT_RUN");report.put("startedUtc",Instant.now().toString());
        report.put("scenarios",cases);report.put("measured",measured);report.put("artifactPaths",artifacts);
        report.put("scope","Actual Fabric test input/native screenshots. Unit, audio, independent numeric and artistic review gates are reported separately; no Computer Use.");
    }

    public static void check(boolean value,String message){if(!value)throw new AssertionError(message);}
    public void run(String id,Task task){
        var row=Objects.requireNonNull(cases.get(id),"Unknown P4 matrix ID");long start=System.nanoTime();
        try{task.run();row.put("status","PASS");row.put("reason","Complete actual assertions assigned to this native case passed; inspect measured evidence and artifacts");}
        catch(Throwable failure){row.put("status","FAIL");row.put("reason",failure.toString());var trace=new java.io.StringWriter();failure.printStackTrace(new java.io.PrintWriter(trace));row.put("stack",trace.toString());}
        row.put("durationMs",(System.nanoTime()-start)/1e6);save();
    }
    public void finish(){report.put("finishedUtc",Instant.now().toString());report.put("status",report.containsKey("fatal")||cases.values().stream().anyMatch(row->"FAIL".equals(row.get("status")))?"FAIL":"PASS_EXECUTED_SUBSET");save();}
    public void save(){try{Files.createDirectories(directory);Files.writeString(directory.resolve("results.json"),JSON.toJson(report));Files.writeString(directory.resolve("frame-times.json"),JSON.toJson(frames));}catch(Exception failure){throw new IllegalStateException("Cannot write actual P4 evidence",failure);}}

    public void shot(ClientGameTestContext ctx,String name)throws Exception{
        if(!name.matches("[a-z0-9_-]+"))throw new IllegalArgumentException("P4 screenshot name");
        long begin=System.nanoTime();Path source=ctx.takeScreenshot("p4-"+name);long end=System.nanoTime();
        Path destination=directory.resolve("screenshots/"+name+".png");Files.createDirectories(destination.getParent());
        Files.copy(source,destination,StandardCopyOption.REPLACE_EXISTING);
        var image=ImageIO.read(destination.toFile());check(image!=null&&image.getWidth()>0&&image.getHeight()>0,"Native screenshot did not decode");
        var row=new LinkedHashMap<String,Object>();row.put("file","screenshots/"+name+".png");row.put("captureBeginMonotonicNs",begin);row.put("captureEndMonotonicNs",end);
        row.put("width",image.getWidth());row.put("height",image.getHeight());frames.add(row);artifacts.add("screenshots/"+name+".png");save();
    }

    public static void click(ClientGameTestContext ctx,ControlRect rectangle){
        double[] raw=ctx.computeOnClient(mc->new double[]{rectangle.centerX()*(double)mc.getWindow().getScreenWidth()/mc.screen.width,rectangle.centerY()*(double)mc.getWindow().getScreenHeight()/mc.screen.height});
        ctx.getInput().setCursorPos(raw[0],raw[1]);ctx.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);ctx.waitTicks(2);
    }
    public static void replaceText(ClientGameTestContext ctx,ControlRect rectangle,String text){
        click(ctx,rectangle);
        // Pinned Fabric TestInputImpl4.3.5+bfe9fcf43e always emits KeyEvent modifiers=0,
        // even while holdKey(CONTROL) is set. Minecraft1.21.11 EditBox reads event modifiers.
        // Dispatch the actual keyboard handler with an explicit Ctrl+A event; typing/focus stay native.
        ctx.runOnClient(mc->{var keyboard=(KeyboardHandlerAccessor)mc.keyboardHandler;long window=mc.getWindow().handle();
            keyboard.invokeOnKey(window,GLFW.GLFW_PRESS,new KeyEvent(GLFW.GLFW_KEY_A,0,GLFW.GLFW_MOD_CONTROL));
            keyboard.invokeOnKey(window,GLFW.GLFW_RELEASE,new KeyEvent(GLFW.GLFW_KEY_A,0,GLFW.GLFW_MOD_CONTROL));});
        ctx.getInput().typeChars(text);ctx.waitTicks(2);
    }
    public static void drag(ClientGameTestContext ctx,ControlRect rectangle,double targetGuiX,double targetGuiY){
        double[] raw=ctx.computeOnClient(mc->new double[]{rectangle.centerX()*(double)mc.getWindow().getScreenWidth()/mc.screen.width,rectangle.centerY()*(double)mc.getWindow().getScreenHeight()/mc.screen.height,targetGuiX*mc.getWindow().getScreenWidth()/mc.screen.width,targetGuiY*mc.getWindow().getScreenHeight()/mc.screen.height});
        ctx.getInput().setCursorPos(raw[0],raw[1]);ctx.getInput().holdMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);ctx.waitTick();
        for(int step=1;step<=4;step++){ctx.getInput().setCursorPos(raw[0]+(raw[2]-raw[0])*step/4,raw[1]+(raw[3]-raw[1])*step/4);ctx.waitTick();}
        ctx.getInput().releaseMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);ctx.waitTicks(2);
    }

    /** Containers may intentionally contain interactive fields; callers select the actual visible controls. */
    public static void controlsInBounds(Map<String,ControlRect> controls,int width,int height){
        for(var entry:controls.entrySet()){
            var r=entry.getValue();check(r.width()>0&&r.height()>0&&r.x()>=0&&r.y()>=0
                &&r.x()+r.width()<=width&&r.y()+r.height()<=height,"Control outside actual GUI: "+entry.getKey()+" "+r+" in "+width+"x"+height);
        }
    }
}
