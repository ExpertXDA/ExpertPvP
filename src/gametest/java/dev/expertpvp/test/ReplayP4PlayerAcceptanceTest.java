package dev.expertpvp.test;

import dev.expertpvp.appearance.ControlRect;
import dev.expertpvp.core.ExpertPvPClient;
import dev.expertpvp.duel.*;
import dev.expertpvp.duel.lifecycle.LifecycleEvent;
import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.player.ReplayPlayerController;
import dev.expertpvp.screens.*;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.*;
import net.minecraft.client.Screenshot;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.level.block.Blocks;
import org.lwjgl.glfw.GLFW;
import javax.imageio.ImageIO;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static dev.expertpvp.test.ReplayP4Evidence.*;

/** Real player/reader/GPU/server acceptance over a literal, explicitly labelled QA history. */
public final class ReplayP4PlayerAcceptanceTest implements FabricClientGameTest {
    private final ReplayP4Evidence evidence=new ReplayP4Evidence("replay-p4-player");
    private final List<ReplayPlayerScreen> screens=new ArrayList<>();
    private final List<Map<String,Object>> positionQueries=new ArrayList<>();
    private ExpertPvPClient app;
    private ReplayP4SyntheticRecording.Fixture fixture,missing;
    private Path largeFixture;
    private ReplayP0Probe.Identity identity;
    private long budgetAtStart;
    private ReplayPlayerScreen primary;

    @Override public void runTest(ClientGameTestContext ctx){
        if(!Boolean.getBoolean("expertpvp.replayP4Player"))return;
        app=ExpertPvPClient.instance();TestSingleplayerContext world=null;
        try{
            ctx.runOnClient(mc->{mc.options.guiScale().set(2);mc.getWindow().setWindowed(1280,720);mc.options.pauseOnLostFocus=false;mc.options.enableVsync().set(false);mc.options.framerateLimit().set(120);mc.options.renderDistance().set(5);mc.options.simulationDistance().set(5);mc.resizeDisplay();mc.setScreen(null);});
            settingsOff(ctx);fixture=ReplayP4SyntheticRecording.write(evidence.directory.resolve("journals"),false);missing=ReplayP4SyntheticRecording.write(evidence.directory.resolve("journals"),true);
            // Fabric yields live client/server scheduling through context waits. Prepare bulky immutable
            // test bytes before opening the integrated world; actual large-file read remains on production worker.
            largeFixture=ReplayP4SyntheticRecording.writeLarge(evidence.directory.resolve("journals"),fixture);
            evidence.measured.put("fixture",Map.of("label","QA SYNTHETIC RECORDING","recordingId",ReplayP4SyntheticRecording.RECORDING,"matchId",ReplayP4SyntheticRecording.MATCH,"bytes",Files.size(fixture.file()),"sha256",sha(fixture.file()),"events",fixture.primary().size(),"roundStarts",fixture.roundStarts(),"scope","Literal test history through real P1 writer. This proves player/native-resource behavior, not P2 capture."));
            budgetAtStart=ctx.computeOnClient(mc->app.matchModules().managedBudget().used());
            world=ctx.worldBuilder().create();setup(ctx,world);final var live=world;
            identity=ctx.computeOnClient(ReplayP0Probe.Identity::capture);ctx.runOnClient(ReplayP0Probe::start);
            ctx.runOnClient(mc->mc.player.swing(InteractionHand.MAIN_HAND));ctx.waitTicks(2);
            check(ReplayP0Probe.value("out/ServerboundSwingPacket")>0,"Typed packet observer positive control missing");
            primary=open(ctx,fixture.file(),fixture.anchors().get(1_000_000L));
            evidence.run("VIEW-01",()->pause(ctx,live));
            evidence.run("VIEW-02",()->speeds(ctx));
            evidence.run("VIEW-03",()->steps(ctx,live));
            evidence.run("VIEW-04",()->repeatSeek(ctx));
            evidence.run("VIEW-05",()->rounds(ctx));
            evidence.run("VIEW-06",()->freeCamera(ctx));
            evidence.run("VIEW-07",()->follow(ctx));
            evidence.run("VIEW-08",()->marker(ctx));
            evidence.run("VIEW-10",()->liveServer(ctx,live));
            close(ctx,primary);
            evidence.run("VIEW-09",()->largeLoading(ctx,live));
            evidence.run("VIEW-11",()->closePending(ctx));
            evidence.run("VIEW-12",()->reload(ctx));
            evidence.run("VIEW-13",()->quality(ctx));
            evidence.run("VIEW-14",()->cycles(ctx));
            evidence.run("VIEW-15",()->newMatch(ctx,live));
            evidence.measured.put("finalProtocol",ReplayP0Probe.packetSnapshot());
            evidence.measured.put("frameIdentityChecks",ReplayP0Probe.checks());assertIdentity(ctx);
            evidence.measured.put("independentPositionQueries",positionQueries);
        }catch(Throwable failure){evidence.report.put("fatal",failure.toString());var stack=new java.io.StringWriter();failure.printStackTrace(new java.io.PrintWriter(stack));evidence.report.put("fatalStack",stack.toString());}
        finally{
            for(var screen:screens)try{ctx.runOnClient(mc->screen.emergencyClose("QA_TEARDOWN"));ctx.waitFor(mc->screen.resourcesReleased(),300);}catch(Throwable failure){evidence.measured.put("cleanup-"+System.identityHashCode(screen),failure.toString());}
            try{ctx.runOnClient(mc->{mc.setScreen(null);ReplayP0Probe.stop();ReplayP4FixtureLabel.clear();if(app.duels().lifecycle().snapshot().active())app.duels().lifecycle().manualFinish(LifecycleEvent.Outcome.UNKNOWN);});settingsOff(ctx);}catch(Throwable failure){evidence.measured.put("cleanup",failure.toString());}
            if(world!=null)world.close();evidence.finish();
        }
        check(!"FAIL".equals(evidence.report.get("status")),"P4 actual player failure: "+evidence.directory.resolve("results.json"));
    }

    private void settingsOff(ClientGameTestContext ctx)throws Exception{
        var done=ctx.computeOnClient(mc->{var next=app.moduleSettings().get();next.analyticsEnabled=false;next.recordingEnabled=false;next.autoOpenReview=false;var future=app.moduleSettings().apply(next);app.matchModules().applySettings(next);return future;});
        ctx.waitFor(mc->done.isDone(),400);done.get(1,TimeUnit.SECONDS);
    }
    private void setup(ClientGameTestContext ctx,TestSingleplayerContext world){
        world.getServer().runCommand("gamemode survival @a");
        world.getServer().runOnServer(server->{var player=server.getPlayerList().getPlayers().getFirst();for(int x=-6;x<=6;x++)for(int z=-6;z<=6;z++){player.level().setBlock(new BlockPos(x,69,z),Blocks.SMOOTH_STONE.defaultBlockState(),3);for(int y=70;y<75;y++)player.level().setBlock(new BlockPos(x,y,z),Blocks.AIR.defaultBlockState(),2);}player.setHealth(20);player.getFoodData().setFoodLevel(20);player.connection.teleport(.5,70,.5,0,0);});
        ctx.waitFor(mc->mc.player!=null&&Math.abs(mc.player.getY()-70)<.05,500);world.getClientWorld().waitForChunksRender();ctx.waitTicks(8);
    }
    private ReplayPlayerScreen create(ClientGameTestContext ctx,Path file,Stamp initial,ReplayPlayerController.IoHook hook){
        var screen=ctx.computeOnClient(mc->{var created=new ReplayPlayerScreen(null,app,file,initial,hook);ReplayP4FixtureLabel.register(created,file);mc.setScreen(created);return created;});screens.add(screen);return screen;
    }
    private ReplayPlayerScreen open(ClientGameTestContext ctx,Path file,Stamp initial){
        var screen=create(ctx,file,initial,ReplayPlayerController.IoHook.NONE);ready(ctx,screen,initial==null?0:initial.timeUs());
        check(ctx.computeOnClient(mc->!screen.isPauseScreen()),"Full player paused the integrated server");return screen;
    }
    private void ready(ClientGameTestContext ctx,ReplayPlayerScreen screen,long time){
        try{ctx.waitFor(mc->screen.closed()||screen.controller().diagnostics().state()==ReplayPlayerController.State.ERROR||mc.screen==screen&&screen.geometry()!=null&&screen.controller().diagnostics().presentedUs()==time&&screen.geometry().diagnostics().worldComplete()&&(time<20_000||screen.geometry().diagnostics().actors().nativePlayers()>=(screen.followedParticipant().isPresent()?1:2)),600);
            check(!screen.closed()&&ctx.computeOnClient(mc->screen.controller().diagnostics().state())!=ReplayPlayerController.State.ERROR,"Player failed before ready: "+diagnostics(ctx,screen));}
        catch(AssertionError failure){evidence.measured.put("ready-timeout-"+System.identityHashCode(screen),diagnostics(ctx,screen));throw failure;}
        assertIdentity(ctx);
    }
    private Map<String,Object> diagnostics(ClientGameTestContext ctx,ReplayPlayerScreen screen){return ctx.computeOnClient(mc->{var row=new LinkedHashMap<String,Object>();row.put("controller",screen.controller().diagnostics());row.put("reason",screen.closeReason());row.put("closed",screen.closed());row.put("released",screen.resourcesReleased());if(screen.geometry()!=null)row.put("geometry",screen.geometry().diagnostics());if(screen.viewport()!=null)row.put("viewport",screen.viewport().diagnosticSnapshot());return row;});}
    private void close(ClientGameTestContext ctx,ReplayPlayerScreen screen){
        evidence.measured.put("before-close-"+System.identityHashCode(screen),diagnostics(ctx,screen));ctx.runOnClient(mc->{screen.onClose();screen.emergencyClose("QA_CLOSED");});
        try{ctx.waitFor(mc->screen.resourcesReleased(),300);}catch(AssertionError failure){evidence.measured.put("retirement-timeout",diagnostics(ctx,screen));throw failure;}
        var state=ctx.computeOnClient(mc->screen.viewport()==null?null:screen.viewport().diagnosticSnapshot());
        if(state!=null)check(state.allOwnedGpuBytes()==0&&state.ownedGpuBytes()==0&&state.retiredGpuBytes()==0&&state.resourcesFreed(),"Closed viewport retains owned GPU allocations");
        evidence.measured.put("after-close-"+System.identityHashCode(screen),diagnostics(ctx,screen));assertIdentity(ctx);
    }
    private void assertIdentity(ClientGameTestContext ctx){check(ctx.computeOnClient(identity::mismatch)==null,"Live level/player/connection/camera/timer/main target/gameMode identity changed");check(ReplayP0Probe.violation()==null,"Frame observer caught a global swap: "+ReplayP0Probe.violation());}
    private ControlRect rect(ClientGameTestContext ctx,ReplayPlayerScreen screen,String key){return ctx.computeOnClient(mc->Objects.requireNonNull(screen.controls().get(key),key));}
    private void click(ClientGameTestContext ctx,ReplayPlayerScreen screen,String key){ReplayP4Evidence.click(ctx,rect(ctx,screen,key));}
    private void seek(ClientGameTestContext ctx,ReplayPlayerScreen screen,Stamp target){ctx.runOnClient(mc->{screen.controller().paused(true);screen.controller().seek(target);});ready(ctx,screen,target.timeUs());ctx.waitTicks(2);}
    private void seek(ClientGameTestContext ctx,ReplayPlayerScreen screen,long time){seek(ctx,screen,fixture.anchors().getOrDefault(time,new Stamp(time,Long.MAX_VALUE,Long.MAX_VALUE)));}
    private String hash(ClientGameTestContext ctx,ReplayPlayerScreen screen){return ctx.computeOnClient(mc->screen.geometry().diagnostics().sceneHash());}
    private void alphaPosition(ClientGameTestContext ctx,ReplayPlayerScreen screen,int tick){
        var pose=ctx.computeOnClient(mc->screen.geometry().spatialPose(ReplayP4SyntheticRecording.A).orElseThrow());double expected=-16+ReplayP4SyntheticRecording.alphaXQ(tick)/4096.0;
        positionQueries.add(Map.of("tick",tick,"selected",ctx.computeOnClient(mc->screen.controller().presentedStamp().orElseThrow()),"actualWorldX",pose.x(),"actualWorldY",pose.y(),"actualWorldZ",pose.z(),"expectedWorldX",expected,"expectedWorldY",70,"expectedWorldZ",-5));
        check(Math.abs(pose.x()-expected)<1e-9&&Math.abs(pose.y()-70)<1e-9&&Math.abs(pose.z()+5)<1e-9,"Published native renderer pose differs from independent literal history at tick"+tick+": "+pose);
    }
    private void fbo(ClientGameTestContext ctx,ReplayPlayerScreen screen,String name)throws Exception{
        Path file=evidence.directory.resolve("screenshots/"+name+".png");Files.createDirectories(file.getParent());var finished=new CompletableFuture<Void>();
        ctx.runOnClient(mc->Screenshot.takeScreenshot(screen.viewport().ownTarget(),image->{try(image){image.writeToFile(file);finished.complete(null);}catch(Throwable failure){finished.completeExceptionally(failure);}}));
        ctx.waitFor(mc->finished.isDone(),200);finished.get(1,TimeUnit.SECONDS);evidence.artifacts.add("screenshots/"+name+".png");
    }
    private long pixelDifferences(String first,String second)throws Exception{
        var a=ImageIO.read(evidence.directory.resolve("screenshots/"+first+".png").toFile());var b=ImageIO.read(evidence.directory.resolve("screenshots/"+second+".png").toFile());check(a.getWidth()==b.getWidth()&&a.getHeight()==b.getHeight(),"FBO dimensions changed");long differences=0;for(int y=0;y<a.getHeight();y++)for(int x=0;x<a.getWidth();x++)if(a.getRGB(x,y)!=b.getRGB(x,y))differences++;return differences;
    }
    private static String sha(Path file)throws Exception{var digest=MessageDigest.getInstance("SHA-256");try(var stream=Files.newInputStream(file)){byte[] buffer=new byte[65536];for(int n;(n=stream.read(buffer))>=0;)if(n!=0)digest.update(buffer,0,n);}return HexFormat.of().formatHex(digest.digest());}

    private void pause(ClientGameTestContext ctx,TestSingleplayerContext world)throws Exception{
        seek(ctx,primary,1_000_000);alphaPosition(ctx,primary,20);String first=hash(ctx,primary);long time=ctx.computeOnClient(mc->primary.controller().clock().timeUs());int server=world.getServer().computeOnServer(s->s.getTickCount());
        fbo(ctx,primary,"pause-before");ctx.waitTicks(12);fbo(ctx,primary,"pause-after");
        check(time==ctx.computeOnClient(mc->primary.controller().clock().timeUs())&&first.equals(hash(ctx,primary)),"Paused source clock/state moved");
        long pixels=pixelDifferences("pause-before","pause-after");evidence.measured.put("pause",Map.of("timeUs",time,"hash",first,"differentPixels",pixels,"serverTicks",world.getServer().computeOnServer(s->s.getTickCount())-server));check(pixels==0,"Paused native FBO changed");check(world.getServer().computeOnServer(s->s.getTickCount())>server,"Live server did not advance while replay was paused");
        var nativeState=ctx.computeOnClient(mc->primary.geometry().diagnostics());check(nativeState.nativeBlockQuads()>100&&nativeState.nativeFluidQuads()>0&&nativeState.actors().nativeArmorLayers()>0&&nativeState.actors().itemQuads()>0,"Native block/fluid/player/armor/item paths are not all active: "+nativeState);
        var atlas=ctx.computeOnClient(mc->{var gpu=primary.viewport().diagnosticSnapshot();long sum=0;for(var copy:gpu.atlasSnapshots()){
            var own=primary.viewport().ownAtlasSnapshotTexture(copy.textureKey());var borrowed=mc.getTextureManager().getTexture(net.minecraft.resources.Identifier.parse(copy.textureKey())).getTexture();
            check(own!=null&&own!=borrowed,"Native atlas snapshot aliases the live texture");
            check(copy.copiedMipLevels()==own.getMipLevels()&&copy.sourceMipLevels()==borrowed.getMipLevels(),"Native atlas metadata disagrees with GPU levels");
            long levels=0;for(int level=0;level<own.getMipLevels();level++)levels+=(long)own.getWidth(level)*own.getHeight(level)*4;
            check(copy.bytes()==levels,"Native atlas metadata claims uncopied mip bytes");sum+=levels;}
            check(sum>0&&sum==gpu.activeAtlasSnapshotBytes()&&sum<=32L*1024*1024,"Own atlas memory is missing or uncharged");return gpu.atlasSnapshots();});
        evidence.measured.put("ownedNativeAtlasSnapshots",atlas);
        evidence.measured.put("nativeAssets",nativeState);evidence.shot(ctx,"native-textures-players-armor-items-world");
    }
    private void speeds(ClientGameTestContext ctx)throws Exception{
        var samples=new ArrayList<Map<String,Object>>();for(double speed:new double[]{2,4,.1,.5,1}){
            seek(ctx,primary,1_000_000);click(ctx,primary,"speed");check(ctx.computeOnClient(mc->primary.controller().clock().speed())==speed,"Native speed cycle chose wrong value");click(ctx,primary,"play");
            long[] start=ctx.computeOnClient(mc->new long[]{System.nanoTime(),primary.controller().clock().timeUs()});ctx.waitTicks(10);long[] end=ctx.computeOnClient(mc->new long[]{System.nanoTime(),primary.controller().clock().timeUs()});
            double expected=(end[0]-start[0])/1000.0*speed,actual=end[1]-start[1];double tolerance=100_000*speed+2;
            samples.add(Map.of("speed",speed,"elapsedNs",end[0]-start[0],"expectedDeltaUs",expected,"actualDeltaUs",actual,"nativeFrameBoundaryToleranceUs",tolerance));
            check(actual>0&&Math.abs(actual-expected)<=tolerance,"Native clock speed disagrees with measured monotonic time: "+samples.getLast());click(ctx,primary,"play");
        }evidence.measured.put("nativeSpeeds",samples);seek(ctx,primary,1_000_000);
        click(ctx,primary,"play");for(int n=0;n<24;n++){ctx.waitTick();evidence.shot(ctx,String.format(Locale.ROOT,"native-animation-%02d",n));}click(ctx,primary,"play");
    }
    private void steps(ClientGameTestContext ctx,TestSingleplayerContext world)throws Exception{
        seek(ctx,primary,fixture.anchors().get(1_000_000L));int before=world.getServer().computeOnServer(s->s.getTickCount());click(ctx,primary,"step-forward");ready(ctx,primary,1_050_000);alphaPosition(ctx,primary,21);fbo(ctx,primary,"step-forward-1050000");click(ctx,primary,"step-back");ready(ctx,primary,1_000_000);alphaPosition(ctx,primary,20);check(ctx.computeOnClient(mc->primary.controller().clock().paused()),"Single-step resumed playback");check(world.getServer().computeOnServer(s->s.getTickCount())>before,"Replay step paused the live server");
        evidence.measured.put("steps",Map.of("previousUs",1_000_000,"nextActualRecordedTickEndUs",1_050_000,"scope","Observed50ms fixture tick ends; no assumed render FPS"));
    }
    private void repeatSeek(ClientGameTestContext ctx)throws Exception{
        seek(ctx,primary,0);seek(ctx,primary,3_000_000);String middle=hash(ctx,primary);alphaPosition(ctx,primary,60);fbo(ctx,primary,"seek-mid-first");seek(ctx,primary,6_000_000);seek(ctx,primary,3_000_000);alphaPosition(ctx,primary,60);fbo(ctx,primary,"seek-mid-repeat");
        check(middle.equals(hash(ctx,primary)),"Repeated target produced different canonical state");long pixels=pixelDifferences("seek-mid-first","seek-mid-repeat");evidence.measured.put("repeatSeek",Map.of("historyUs",List.of(0,3_000_000,6_000_000,3_000_000),"hash",middle,"differentPixels",pixels));check(pixels==0,"Repeated fixed-time native FBO differs");
    }
    private void rounds(ClientGameTestContext ctx)throws Exception{
        var actual=ctx.computeOnClient(mc->primary.controller().info().orElseThrow().boundaries().stream().filter(event->event.event() instanceof MatchRoundEvent boundary&&boundary.signal()==MatchSignal.ROUND_START).map(TimedEvent::stamp).toList());check(actual.equals(fixture.roundStarts()),"BO3 source has wrong round start identities");
        for(int n=0;n<3;n++){click(ctx,primary,"round");ready(ctx,primary,fixture.roundStarts().get(n).timeUs());check(ctx.computeOnClient(mc->primary.controller().presentedStamp().orElseThrow()).equals(fixture.roundStarts().get(n)),"Round selector lost event sequence");evidence.shot(ctx,"round-"+(n+1));}
        check(ctx.computeOnClient(mc->primary.controller().info().orElseThrow().header().recordingId()).equals(ReplayP4SyntheticRecording.RECORDING),"Round selection switched physical recording");evidence.measured.put("BO3",actual);
    }
    private void freeCamera(ClientGameTestContext ctx)throws Exception{
        seek(ctx,primary,1_000_000);var before=ctx.computeOnClient(mc->primary.cameraSnapshot());var live=ctx.computeOnClient(mc->List.of(mc.player.getX(),mc.player.getY(),mc.player.getZ(),(double)mc.player.getYRot(),(double)mc.player.getXRot()));var packets=ReplayP0Probe.packetSnapshot();
        var viewport=rect(ctx,primary,"viewport");ReplayP4Evidence.drag(ctx,viewport,viewport.centerX()+18,viewport.centerY()+8);ctx.getInput().holdKey(GLFW.GLFW_KEY_W);ctx.getInput().holdKey(GLFW.GLFW_KEY_D);ctx.getInput().holdKey(GLFW.GLFW_KEY_E);ctx.waitTicks(8);ctx.getInput().releaseKey(GLFW.GLFW_KEY_W);ctx.getInput().releaseKey(GLFW.GLFW_KEY_D);ctx.getInput().releaseKey(GLFW.GLFW_KEY_E);
        var after=ctx.computeOnClient(mc->primary.cameraSnapshot());check(!before.equals(after),"Free camera did not respond to native input");check(live.equals(ctx.computeOnClient(mc->List.of(mc.player.getX(),mc.player.getY(),mc.player.getZ(),(double)mc.player.getYRot(),(double)mc.player.getXRot()))),"Viewer navigation moved or turned live player");check(ReplayP0Probe.difference(packets,ReplayP0Probe.packetSnapshot(),"out/gameplayActions")==0&&ReplayP0Probe.difference(packets,ReplayP0Probe.packetSnapshot(),"out/activePlayerInput")==0,"Viewer input emitted gameplay actions");evidence.measured.put("freeCamera",Map.of("before",before,"after",after,"livePlayer",live,"packetsBefore",packets,"packetsAfter",ReplayP0Probe.packetSnapshot()));assertIdentity(ctx);evidence.shot(ctx,"free-camera-native-input");
    }
    private void follow(ClientGameTestContext ctx)throws Exception{
        seek(ctx,primary,1_000_000);click(ctx,primary,"camera");var standing=ctx.computeOnClient(mc->primary.cameraSnapshot());double x=-16+ReplayP4SyntheticRecording.alphaXQ(20)/4096.0;
        check(Math.abs(standing.x()-(x+64))<1e-5&&Math.abs(standing.y()-7.62)<1e-4&&Math.abs(standing.z()-59)<1e-5,"First-person standing eye differs from literal recorded pose: "+standing);
        check(Math.abs(standing.yaw()+100)<.01&&Math.abs(standing.pitch()-15)<.01,"Recorded head/pitch were not used for participant viewpoint: "+standing);evidence.shot(ctx,"follow-alpha-standing");
        seek(ctx,primary,2_500_000);var swim=ctx.computeOnClient(mc->primary.cameraSnapshot());check(Math.abs(swim.y()-6.4)<1e-4,"Swimming eye remained standing height");evidence.shot(ctx,"follow-alpha-swimming");click(ctx,primary,"camera");var beta=ctx.computeOnClient(mc->primary.cameraSnapshot());check(Math.abs(beta.y()-6.4)<1e-4&&Math.abs(beta.yaw()+160)<.02,"Second participant viewpoint incorrect");evidence.shot(ctx,"follow-beta-fall-flying");click(ctx,primary,"camera");assertIdentity(ctx);evidence.measured.put("follow",Map.of("standing",standing,"swimming",swim,"second",beta,"fidelity","Recorded spatial/head/eye pose; FOV/bob and first-person hands remain explicitly approximate"));
    }
    private void marker(ClientGameTestContext ctx)throws Exception{
        seek(ctx,primary,1_000_000);var markers=ctx.computeOnClient(mc->primary.timelineMarkers());var same=markers.stream().filter(stamp->stamp.timeUs()==50_000).toList();check(same.size()==3,"Expected three equal-time ACCEPTED/MATCH_START/ROUND_START markers");var line=rect(ctx,primary,"timeline");long start=ctx.computeOnClient(mc->primary.controller().clock().startUs()),end=ctx.computeOnClient(mc->primary.controller().clock().endUs());int x=line.x()+(int)(line.width()*(50_000-start)/(double)(end-start));
        var seen=new ArrayList<Stamp>();for(int n=0;n<3;n++){ReplayP4Evidence.click(ctx,new ControlRect(x-1,line.y()+5,2,10));ctx.waitFor(mc->primary.controller().presentedStamp().map(value->value.equals(same.get(seen.size()))).orElse(false),300);seen.add(ctx.computeOnClient(mc->primary.controller().presentedStamp().orElseThrow()));}
        check(seen.equals(same),"Native marker clicks lost equal-time eventSeq ordering");evidence.measured.put("clickedMarkerStamps",seen);evidence.shot(ctx,"timeline-equal-time-marker-sequence");
    }
    private void liveServer(ClientGameTestContext ctx,TestSingleplayerContext world)throws Exception{
        seek(ctx,primary,1_000_000);int begin=world.getServer().computeOnServer(s->s.getTickCount()),next=0;var before=ReplayP0Probe.packetSnapshot();var samples=new ArrayList<Map<String,Object>>();
        while(world.getServer().computeOnServer(s->s.getTickCount())-begin<1000){int elapsed=world.getServer().computeOnServer(s->s.getTickCount())-begin;
            if(elapsed>=next&&next<1000){int index=next/200;boolean issued=world.getServer().computeOnServer(server->{var player=server.getPlayerList().getPlayers().getFirst();if(!((ReplayP4KeepAliveBridge)player.connection).expertpvp$p4Challenge(0x50340000L+index))return false;player.connection.send(new ClientboundSystemChatPacket(Component.literal("P4 controlled live chat "+index),false));player.connection.teleport(.5+index*.125,70,.5,index*9,0);return true;});if(issued)next+=200;}
            ctx.waitTicks(20);assertIdentity(ctx);check(ctx.computeOnClient(mc->mc.screen==primary),"Viewer closed during controlled live protocol test");samples.add(Map.of("serverTick",world.getServer().computeOnServer(s->s.getTickCount()),"identityChecks",ReplayP0Probe.checks()));if(samples.size()>150)throw new AssertionError("1000 server tick deadline exceeded");
        }
        var after=ReplayP0Probe.packetSnapshot();int ticks=world.getServer().computeOnServer(s->s.getTickCount())-begin;check(ReplayP0Probe.difference(before,after,"in/ClientboundKeepAlivePacket")>=5&&ReplayP0Probe.difference(before,after,"out/ServerboundKeepAlivePacket")>=5,"Controlled keepalive did not round-trip through real channel");check(ReplayP0Probe.difference(before,after,"in/ClientboundPlayerPositionPacket")>=5&&ReplayP0Probe.difference(before,after,"out/ServerboundAcceptTeleportationPacket")>=5,"Live position corrections were suppressed");check(ReplayP0Probe.difference(before,after,"in/ClientboundSystemChatPacket")>=5,"Live chat was suppressed");check(ReplayP0Probe.difference(before,after,"out/gameplayActions")==0,"Paused viewer generated gameplay packets");evidence.measured.put("liveServer",Map.of("ticks",ticks,"before",before,"after",after,"samples",samples,"livePlayer",ctx.computeOnClient(mc->List.of(mc.player.getX(),mc.player.getY(),mc.player.getZ(),(double)mc.player.getYRot()))));evidence.shot(ctx,"live-server-1000-ticks");
    }
    private void largeLoading(ClientGameTestContext ctx,TestSingleplayerContext world)throws Exception{
        Path large=largeFixture;var reached=new CountDownLatch(1);var release=new CountDownLatch(1);var thread=new AtomicReference<String>();var cancelled=new AtomicBoolean();
        ReplayPlayerController.IoHook hook=(phase,cancel)->{if(phase==ReplayPlayerController.IoPhase.BEFORE_PUBLICATION){thread.set(Thread.currentThread().getName());reached.countDown();while(!release.await(20,TimeUnit.MILLISECONDS)){if(cancel.getAsBoolean()){cancelled.set(true);return;}}}};
        ReplayPlayerScreen screen=create(ctx,large,fixture.anchors().get(1_000_000L),hook);
        try{ctx.waitFor(mc->reached.getCount()==0,1200);int tick=world.getServer().computeOnServer(s->s.getTickCount());long checks=ReplayP0Probe.checks();evidence.shot(ctx,"large-file-verified-worker-held");ctx.waitTicks(8);check(ReplayP0Probe.checks()>checks&&world.getServer().computeOnServer(s->s.getTickCount())>tick,"Native UI/server stalled while verified large-file worker was held");check(ctx.computeOnClient(mc->screen.geometry()==null),"Worker published held candidate early");click(ctx,screen,"close");ctx.waitFor(mc->screen.closed(),100);ctx.waitFor(mc->cancelled.get(),100);release.countDown();ctx.waitFor(mc->screen.resourcesReleased(),400);check(cancelled.get(),"Loading worker did not observe actual generation cancellation");check(ctx.computeOnClient(mc->screen.geometry()==null),"Stale candidate created geometry after close");evidence.measured.put("largeLoading",Map.of("bytes",Files.size(large),"sha256",sha(large),"hookPhase","BEFORE_PUBLICATION after actual verification+seek","worker",thread.get(),"cancelledObserved",cancelled.get(),"released",ctx.computeOnClient(mc->screen.resourcesReleased())));}
        finally{release.countDown();ctx.runOnClient(mc->screen.emergencyClose("QA_LARGE_CLEANUP"));ctx.waitFor(mc->screen.resourcesReleased(),400);}
    }
    private void closePending(ClientGameTestContext ctx)throws Exception{
        var screen=open(ctx,fixture.file(),fixture.anchors().get(1_000_000L));long generation=ctx.computeOnClient(mc->screen.viewport().diagnosticSnapshot().generation());ctx.runOnClient(mc->{screen.controller().seekUs(5_000_000);screen.viewport().injectCloseDuringNextDraw();});ctx.waitFor(mc->screen.closed(),150);check(ctx.computeOnClient(mc->screen.viewport().diagnosticSnapshot().generation())>generation,"Pending draw close did not invalidate GPU generation");close(ctx,screen);evidence.measured.put("pendingDrawClose",diagnostics(ctx,screen));
    }
    private void reload(ClientGameTestContext ctx)throws Exception{
        var screen=open(ctx,fixture.file(),fixture.anchors().get(1_000_000L));long generation=ctx.computeOnClient(mc->screen.viewport().diagnosticSnapshot().generation());var future=ctx.computeOnClient(mc->mc.reloadResourcePacks());ctx.waitFor(mc->screen.closed(),300);check("RESOURCE_RELOAD".equals(screen.closeReason()),"Reload did not safely close active player: "+screen.closeReason());ctx.waitFor(mc->future.isDone()&&mc.getOverlay()==null,1200);future.get(1,TimeUnit.SECONDS);close(ctx,screen);check(ctx.computeOnClient(mc->screen.viewport().diagnosticSnapshot().generation())>generation,"Reload retained GPU generation");var reopened=open(ctx,fixture.file(),fixture.anchors().get(1_000_000L));evidence.shot(ctx,"resource-reload-reopened-native-assets");evidence.measured.put("reloadReopened",diagnostics(ctx,reopened));close(ctx,reopened);
    }
    private void quality(ClientGameTestContext ctx)throws Exception{
        var screen=open(ctx,missing.file(),missing.anchors().get(1_000_000L));var flags=ctx.computeOnClient(mc->screen.geometry().fidelity());check(flags.stream().anyMatch(flag->flag.contains("MISSING_RESOURCE")||flag.contains("MISSING_BLOCK")),"Missing recorded block resource was silently treated as full fidelity");check(ctx.computeOnClient(mc->screen.geometry().diagnostics().missingBlocks())>0,"Missing block did not reach actual baked-resource resolution");evidence.shot(ctx,"missing-block-visible-degradation");click(ctx,screen,"details");check(ctx.computeOnClient(mc->mc.screen instanceof ReplayQualityScreen),"Quality action did not open actual limitations UI");evidence.shot(ctx,"quality-missing-resource-explanation");ctx.getInput().pressKey(GLFW.GLFW_KEY_ESCAPE);ctx.waitTicks(2);evidence.measured.put("missingResource",Map.of("flags",flags,"fixtureSha256",sha(missing.file())));close(ctx,screen);
    }
    private void cycles(ClientGameTestContext ctx)throws Exception{
        var defaultOpened=open(ctx,fixture.file(),null);var initialCamera=ctx.computeOnClient(mc->defaultOpened.cameraSnapshot());fbo(ctx,defaultOpened,"default-open-before-actors");seek(ctx,defaultOpened,1_000_000);alphaPosition(ctx,defaultOpened,20);var focusedCamera=ctx.computeOnClient(mc->defaultOpened.cameraSnapshot());check(!initialCamera.equals(focusedCamera),"First actual entity sample did not reframe an initially empty recording");fbo(ctx,defaultOpened,"default-open-after-actors");long changed=pixelDifferences("default-open-before-actors","default-open-after-actors");check(changed>1000,"Default-open then actor seek did not visibly render the scene");evidence.shot(ctx,"default-open-then-native-actors");evidence.measured.put("emptyToFirstActors",Map.of("cameraBefore",initialCamera,"cameraAfter",focusedCamera,"changedFboPixels",changed));close(ctx,defaultOpened);
        var rows=new ArrayList<Map<String,Object>>();for(int n=0;n<8;n++){var screen=open(ctx,fixture.file(),fixture.anchors().get(n%2==0?1_000_000L:3_000_000L));ctx.runOnClient(mc->screen.controller().seekUs(5_000_000));ctx.waitTick();close(ctx,screen);rows.add(diagnostics(ctx,screen));}
        long remaining=ctx.computeOnClient(mc->app.matchModules().managedBudget().used());check(remaining==budgetAtStart,"Open/close cycles leaked shared managed memory: baseline"+budgetAtStart+" current"+remaining);evidence.measured.put("cycles",Map.of("count",8,"managedBefore",budgetAtStart,"managedAfter",remaining,"retirements",rows));
    }
    private void newMatch(ClientGameTestContext ctx,TestSingleplayerContext world)throws Exception{
        ctx.runOnClient(mc->{var profiles=new DuelProfiles();var p=new ServerDuelProfile();p.id="qa-p4-viewer";p.name="QA native viewer closure";p.profileVersion=1;p.addresses.add("qa-p4.invalid");p.notification.sound=false;p.notification.visual=false;p.notification.rounds=false;var rule=new ServerDuelProfile.Rule(DuelEvent.Source.SYSTEM,DuelEvent.Role.MATCH_ACCEPTED,"P4 NEW MATCH",ServerDuelProfile.Match.EXACT);rule.id="p4-exact-accepted";rule.startsNewMatch=true;p.rules.add(rule);profiles.servers.add(p);app.duels().configure(profiles);app.duels().lifecycle().connect("qa-p4.invalid",mc.player.getUUID(),mc.player.getName().getString());});
        var screen=open(ctx,fixture.file(),fixture.anchors().get(1_000_000L));float health=ctx.computeOnClient(mc->mc.player.getHealth());
        world.getServer().runOnServer(server->{var player=server.getPlayerList().getPlayers().getFirst();player.hurtServer(player.level(),player.damageSources().generic(),4);});ctx.waitFor(mc->mc.player.getHealth()<health,200);check(ctx.computeOnClient(mc->mc.screen==screen),"Nonfatal live damage did not occur while player was still displayed");evidence.shot(ctx,"live-player-vulnerable-during-viewer");
        click(ctx,screen,"details");check(ctx.computeOnClient(mc->mc.screen instanceof ReplayQualityScreen),"Actual quality child did not open before incoming duel");
        world.getServer().runOnServer(server->server.getPlayerList().getPlayers().getFirst().connection.send(new ClientboundSystemChatPacket(Component.literal("P4 NEW MATCH"),false)));ctx.waitFor(mc->app.duels().lifecycle().snapshot().active()&&screen.closed()&&mc.screen==null,300);String reason=screen.closeReason();check("NEW_MATCH".equals(reason),"Reliable native accepted signal did not close viewer: "+reason);ctx.waitFor(mc->screen.resourcesReleased(),300);assertIdentity(ctx);check(ctx.computeOnClient(mc->!ReplayPlayerScreen.hasActiveViewerReference()&&!screen.holdsPublishedSceneReference()),"Closed quality-child path retained the active viewer or published scene");check(ctx.computeOnClient(mc->!app.matchModules().recording().active()&&!app.matchModules().diagnostics().analytics()),"Viewer/new match enabled opt-in collection");evidence.measured.put("newMatch",Map.of("closeReason",reason,"healthBefore",health,"healthAfter",ctx.computeOnClient(mc->mc.player.getHealth()),"lifecycle",ctx.computeOnClient(mc->app.duels().lifecycle().snapshot()),"resourcesReleased",ctx.computeOnClient(mc->screen.resourcesReleased()),"qualityChildClosed",true,"activeViewerReference",ctx.computeOnClient(mc->ReplayPlayerScreen.hasActiveViewerReference()),"publishedSceneReference",ctx.computeOnClient(mc->screen.holdsPublishedSceneReference())));evidence.shot(ctx,"new-match-safely-closed-viewer");
    }
}
