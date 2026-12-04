package dev.expertpvp.test;

import dev.expertpvp.core.ExpertPvPClient;
import dev.expertpvp.duel.*;
import dev.expertpvp.duel.lifecycle.LifecycleEvent;
import dev.expertpvp.modules.*;
import dev.expertpvp.replay.capture.*;
import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.playback.*;
import dev.expertpvp.replay.storage.*;
import dev.expertpvp.replay.storage.library.StorageModel.*;
import dev.expertpvp.screens.*;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.*;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.client.Screenshot;
import net.minecraft.world.item.*;
import net.minecraft.world.level.block.Blocks;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static dev.expertpvp.test.ReplayP4Evidence.*;

/** Fixed-duration actual application capture. It never waits for baseline completeness before stopping. */
public final class ReplayP6ColdStartAcceptanceTest implements FabricClientGameTest {
    private static final long CAPTURE_US=2_600_000;
    private final ReplayP6Evidence evidence=new ReplayP6Evidence("replay-p6-coldstart");
    private final AtomicBoolean armed=new AtomicBoolean(),stopIssued=new AtomicBoolean();
    private final List<Tick> ticks=new ArrayList<>();
    private ExpertPvPClient app;private volatile MinecraftServer server;private volatile UUID match;
    private long stopRequestedUs;private UUID self,other;
    private record Tick(long clientTick,long timeUs,long cells,long workNanos,int builders,long frozen,long totalCells,long queue,long managed){}
    private record SectionResult(SectionPos position,int known,int unknown,int nonAir,Coverage coverage){}
    private record Result(UUID recording,long sourceLastUs,int floorStone,int floorAir,int floorUnknown,int floorSky15,int floorSkyUnknown,int centreKnown,int players,
                          long known,long unknown,long nonAir,List<SectionResult> sections,String sha256,String stateHash){}
    @Override public void runTest(ClientGameTestContext ctx){
        if(!Boolean.getBoolean("expertpvp.replayP6ColdStart"))return;
        app=ExpertPvPClient.instance();TestSingleplayerContext world=null;var remote=new AtomicReference<ReplayP2ServerFixtures.Remote>();
        try{
            evidence.report.put("scope","P6-COLDSTART-001 supplemental correctness regression only; all PERF/COMP/REL rows stay NOT_RUN. Actual app BOTH_ON/default capture budgets, two native players and169 smooth-stone floor cells. Stop is scheduled at literal match timeline2.6s without consulting baseline/coverage. Tick diagnostics are test overhead, not benchmark results. No synthetic writer/no Computer Use.");
            ctx.runOnClient(mc->{mc.options.guiScale().set(2);mc.getWindow().setWindowed(1440,900);mc.options.pauseOnLostFocus=false;mc.options.enableVsync().set(false);mc.resizeDisplay();mc.setScreen(null);});
            settings(ctx,false,false);world=ctx.worldBuilder().create();final var arena=world;setup(ctx,arena);self=ctx.computeOnClient(mc->mc.player.getUUID());
            arena.getServer().runOnServer(nativeServer->{server=nativeServer;var recipient=nativeServer.getPlayerList().getPlayers().getFirst();var player=ReplayP2ServerFixtures.remote(nativeServer,recipient,761906,96,3.5,70,.5,60,110);ReplayP2ServerFixtures.equipment(recipient,player,new ItemStack(Items.DIAMOND_SWORD),new ItemStack(Items.SHIELD));remote.set(player);});
            ctx.waitFor(mc->remote.get()!=null&&mc.level.getEntity(remote.get().id())!=null,400);other=remote.get().uuid();configure(ctx);settings(ctx,true,true);
            ClientTickEvents.END_CLIENT_TICK.register(mc->{
                if(!armed.get()||!app.duels().lifecycle().snapshot().active())return;
                match=app.duels().lifecycle().snapshot().matchId();long time=app.duels().lifecycle().timeline().timeUs();var d=app.matchModules().recording().diagnostics();var c=d.capture();
                if(ticks.size()<128)ticks.add(new Tick(d.clientTickSeq(),time,c.cellsCopiedLastTick(),c.lastTickNanos(),c.builders(),c.frozenSections(),c.totalCellsCopied(),c.queueOwnedBytes(),c.managedUsedBytes()));
                if(time>=CAPTURE_US&&stopIssued.compareAndSet(false,true)){stopRequestedUs=time;armed.set(false);MinecraftServer nativeServer=server;nativeServer.execute(()->{var recipient=nativeServer.getPlayerList().getPlayers().getFirst();recipient.connection.send(new ClientboundSystemChatPacket(Component.literal("P6 COLD ROUND END"),false));recipient.connection.send(new ClientboundSystemChatPacket(Component.literal("P6 COLD END"),false));});}
            });
            armed.set(true);say(arena,"P6 COLD ACCEPTED");say(arena,"P6 COLD START");ctx.waitFor(mc->stopIssued.get()&&!app.duels().lifecycle().snapshot().active(),400);settled(ctx);
            check(match!=null&&stopRequestedUs>=CAPTURE_US&&stopRequestedUs<CAPTURE_US+250_000,"Fixed stop deadline was missed: "+stopRequestedUs);
            var samples=ctx.computeOnClient(mc->List.copyOf(ticks));check(!samples.isEmpty()&&samples.size()<128,"Cold capture tick sample bound failed");for(var sample:samples){check(sample.cells()<=4096,"Default cell cap exceeded");check(sample.queue()<=8L*1024*1024&&sample.managed()<=96L*1024*1024,"Capture queue/managed admission exceeded");}
            var manifest=ctx.computeOnClient(mc->app.matchModules().manifest(match).orElseThrow());check(manifest.segments().size()==1,"Cold duel unexpectedly rotated physical source");UUID recording=manifest.segments().getFirst().recordingId();var last=ctx.computeOnClient(mc->app.matchModules().recording().lastClosed().orElseThrow());
            long revision;try(var view=await(ctx,app.replayStorage().getView(match))){revision=view.value().revision();}var saved=await(ctx,app.replayStorage().save(match,revision));check(saved.code()==Code.SAVED||saved.code()==Code.PROTECTED_PENDING_MOVE,"Cold fixture could not be protected for inspection");
            Result result=read(ctx,recording);evidence.measured.put("coldStartCapture",result);evidence.measured.put("tickSamples",samples);evidence.measured.put("completedCaptureTelemetry",last.captureResult().telemetry());evidence.measured.put("timing",Map.of("requestedDurationUs",CAPTURE_US,"stopRequestedAtUs",stopRequestedUs,"actualFinalEventUs",result.sourceLastUs(),"baselineReadinessWait",false));evidence.measured.put("defaultBudgets",CaptureSettings.DEFAULT);evidence.save();
            check(result.floorStone()==169&&result.floorAir()==0&&result.floorUnknown()==0,"Fixed2.6s cold duel floor target169 failed: "+result);check(result.centreKnown()==4096,"Centre did not complete before moving to distant sections");check(result.players()==2&&result.nonAir()>=169,"Native recorded scene lacks two participants or floor");check(result.floorSky15()==169&&result.floorSkyUnknown()==0,"Native sky-light fixture above floor is not fully observed15: "+result);
            preview(ctx,recording);evidence.measured.put("P6-COLDSTART-001",Map.of("status","PASS","scope","Only fixed-duration cold-start correctness; no PERF/COMP/REL acceptance inferred","floor",169,"centreKnown",4096,"twoNativePlayers",true));
        }catch(Throwable failure){evidence.report.put("fatal",failure.toString());var trace=new StringWriter();failure.printStackTrace(new PrintWriter(trace));evidence.report.put("fatalStack",trace.toString());}
        finally{armed.set(false);try{ctx.runOnClient(mc->{ReplayPlayerScreen.closeActiveForMatch();app.replayUi().currentReview().ifPresent(CombatReviewScreen::dismiss);mc.setScreen(null);if(app.duels().lifecycle().snapshot().active())app.duels().lifecycle().manualFinish(LifecycleEvent.Outcome.UNKNOWN);});settings(ctx,false,false);settled(ctx);}catch(Throwable cleanup){evidence.report.put("cleanupFailure",cleanup.toString());}if(world!=null){final var closing=world;if(remote.get()!=null)try{closing.getServer().runOnServer(nativeServer->ReplayP2ServerFixtures.remove(nativeServer.getPlayerList().getPlayers().getFirst(),remote.get()));}catch(Throwable cleanup){evidence.report.put("remoteCleanupFailure",cleanup.toString());}world.close();}server=null;evidence.finish();}
        check(!"FAIL".equals(evidence.report.get("status")),"P6 cold-start regression failed: "+evidence.directory.resolve("results.json"));
    }
    private void setup(ClientGameTestContext ctx,TestSingleplayerContext world){world.getServer().runCommand("gamemode creative @a");world.getServer().runOnServer(nativeServer->{var player=nativeServer.getPlayerList().getPlayers().getFirst();for(int x=-6;x<=6;x++)for(int z=-6;z<=6;z++){player.level().setBlock(new BlockPos(x,69,z),Blocks.SMOOTH_STONE.defaultBlockState(),3);for(int y=70;y<75;y++)player.level().setBlock(new BlockPos(x,y,z),Blocks.AIR.defaultBlockState(),2);}player.connection.teleport(.5,70,.5,0,-30);});ctx.waitFor(mc->mc.player!=null&&Math.abs(mc.player.getY()-70)<.1,500);world.getClientWorld().waitForChunksRender();ctx.waitTicks(5);}
    private void configure(ClientGameTestContext ctx){ctx.runOnClient(mc->{var profiles=new DuelProfiles();var p=new ServerDuelProfile();p.id="expertpvp-p6-cold-native";p.name="P6 cold native regression";p.profileVersion=6;p.addresses.add("qa.invalid");p.notification.sound=false;p.notification.visual=false;rule(p,"accepted",DuelEvent.Role.MATCH_ACCEPTED,"P6 COLD ACCEPTED").startsNewMatch=true;rule(p,"start",DuelEvent.Role.MATCH_START,"P6 COLD START");rule(p,"round-end",DuelEvent.Role.ROUND_END,"P6 COLD ROUND END");rule(p,"end",DuelEvent.Role.MATCH_END,"P6 COLD END").outcome=LifecycleEvent.Outcome.UNKNOWN;profiles.servers.add(p);app.duels().configure(profiles);app.duels().lifecycle().connect("qa.invalid",self,mc.player.getName().getString());app.duels().lifecycle().participants(List.of(new LifecycleEvent.Participant(self,mc.player.getName().getString()),new LifecycleEvent.Participant(other,"P6 native other")));});}
    private static ServerDuelProfile.Rule rule(ServerDuelProfile p,String id,DuelEvent.Role role,String value){var rule=new ServerDuelProfile.Rule(DuelEvent.Source.SYSTEM,role,value,ServerDuelProfile.Match.EXACT);rule.id=id;p.rules.add(rule);return rule;}
    private static void say(TestSingleplayerContext world,String value){world.getServer().runOnServer(nativeServer->nativeServer.getPlayerList().getPlayers().getFirst().connection.send(new ClientboundSystemChatPacket(Component.literal(value),false)));}
    private void settings(ClientGameTestContext ctx,boolean analytics,boolean recording)throws Exception{await(ctx,ctx.computeOnClient(mc->{var value=app.moduleSettings().get();value.analyticsEnabled=analytics;value.recordingEnabled=recording;value.autoOpenReview=false;return app.applyModuleSettingsAsync(value);}));}
    private Result read(ClientGameTestContext ctx,UUID recording)throws Exception{return await(ctx,app.replayStorage().executeBulk(context->{
        var permit=context.acquireRead(recording);Path out=evidence.directory.resolve("source-recordings").resolve(recording.toString());Files.createDirectories(out);
        try(var reader=new EprjJournalReader(permit.path(),EprjLimits.DEFAULT,context.budget(),(confirmed,failure)->{if(!confirmed)permit.retainCloseUncertain("Cold-start inspection reader close unconfirmed: "+failure);})){require(reader.status()==EprjJournalReader.Status.READY,"Cold physical source is not READY");var blocks=new HashMap<Integer,String>();for(int i=0;i<reader.frameCount();i++)try(var frame=reader.leaseFrame(i)){if(frame.frame().payload() instanceof BlockDictionary dictionary)for(var entry:dictionary.entries())blocks.put(entry.id(),entry.key());}
            try(var session=reader.openSession()){
                var reducer=new SceneMaterializer(session.pages());try(var events=session.eventsAfter(null)){while(events.hasNext())reducer.accept(events.next());}var scene=reducer.snapshot();int stone=0,air=0,unknownFloor=0,sky15=0,skyUnknown=0,centre=0,players=0;long known=0,unknown=0,nonAir=0;var rows=new ArrayList<SectionResult>();
                for(var entry:scene.sections().entrySet()){int k=0,n=0;for(int i=0;i<4096;i++){int state=entry.getValue().cells().stateAt(i);if(state!=0){k++;if(!"minecraft:air".equals(blocks.get(state)))n++;}}known+=k;unknown+=4096-k;nonAir+=n;if(entry.getKey().equals(new SectionPos(0,4,0)))centre=k;rows.add(new SectionResult(entry.getKey(),k,4096-k,n,entry.getValue().assignment().coverage()));}
                for(int x=-6;x<=6;x++)for(int z=-6;z<=6;z++){var section=scene.sections().get(new SectionPos(Math.floorDiv(x,16),4,Math.floorDiv(z,16)));int state=section==null?0:section.cells().stateAt((5<<8)|((z&15)<<4)|(x&15));if(state==0)unknownFloor++;else if("minecraft:smooth_stone".equals(blocks.get(state)))stone++;else if("minecraft:air".equals(blocks.get(state)))air++;else throw new IOException("Native floor was recorded with a wrong block state");Bytes sky=section==null?Bytes.EMPTY:section.sourcePage().skyLight();int above=(6<<8)|((z&15)<<4)|(x&15);if(sky.size()!=2048)skyUnknown++;else if(((sky.at(above>>>1)>>>((above&1)*4))&15)==15)sky15++;}
                for(var entity:scene.entities().values())if(self.equals(entity.spawn().participantUuid())||other.equals(entity.spawn().participantUuid()))players++;
                for(Path file:List.of(permit.path(),permit.path().resolveSibling(recording+".idx"),permit.path().resolveSibling(recording+".json"))){String before=sha(file);Files.copy(file,out.resolve(file.getFileName()));require(before.equals(sha(file))&&before.equals(sha(out.resolve(file.getFileName()))),"Cold portable fixture bytes changed");}
                return new Result(recording,scene.stamp().timeUs(),stone,air,unknownFloor,sky15,skyUnknown,centre,players,known,unknown,nonAir,List.copyOf(rows),permit.expectedIdentity().sha256(),scene.canonicalHash());
            }
        }
    }));}
    private void preview(ClientGameTestContext ctx,UUID recording)throws Exception{
        ctx.runOnClient(mc->app.replayUi().refreshLibrary());ctx.waitFor(mc->app.replayUi().entries().stream().anyMatch(entry->entry.matchId().equals(match)),600);check(ctx.computeOnClient(mc->app.replayUi().openReview(null,match)),"Cold source review refused");ctx.waitFor(mc->mc.screen instanceof CombatReviewScreen,600);var review=ctx.computeOnClient(mc->(CombatReviewScreen)mc.screen);click(ctx,ctx.computeOnClient(mc->review.controls().get("replay")));ctx.waitFor(mc->mc.screen instanceof ReplayPlayerScreen,600);var player=ctx.computeOnClient(mc->(ReplayPlayerScreen)mc.screen);ctx.waitFor(mc->player.viewport()!=null&&player.viewport().diagnosticSnapshot().frames()>1,800);ctx.runOnClient(mc->{player.controller().paused(true);player.controller().seekUs(player.controller().clock().endUs());});ctx.waitFor(mc->player.geometry()!=null&&player.geometry().diagnostics().worldComplete()&&player.geometry().diagnostics().nativeBlockQuads()>=169&&player.geometry().diagnostics().actors().nativePlayers()==2,1200);
        var camera=ctx.computeOnClient(mc->player.cameraSnapshot());check(Float.isFinite(camera.x())&&Float.isFinite(camera.y())&&Float.isFinite(camera.z())&&Float.isFinite(camera.yaw())&&Float.isFinite(camera.pitch()),"Default own replay camera is invalid");floorLighting(ctx,player);for(int i=0;i<4;i++){ctx.waitTicks(2);evidence.shot(ctx,"native-floor-two-players-"+i);}evidence.measured.put("nativePreview",ctx.computeOnClient(mc->Map.of("geometry",player.geometry().diagnostics(),"viewport",player.viewport().diagnosticSnapshot(),"camera",player.cameraSnapshot(),"source",recording)));click(ctx,ctx.computeOnClient(mc->player.controls().get("close")));ctx.waitFor(mc->player.resourcesReleased(),800);ctx.runOnClient(mc->{app.replayUi().currentReview().ifPresent(CombatReviewScreen::dismiss);mc.setScreen(null);});
    }
    private void floorLighting(ClientGameTestContext ctx,ReplayPlayerScreen player)throws Exception{
        var mesh=ctx.computeOnClient(mc->player.geometry().worldMeshEvidence(0,512));ByteBuffer vertices=ByteBuffer.wrap(mesh.packedBlockVertices().array()).order(ByteOrder.LITTLE_ENDIAN);int upQuads=0,sky15Quads=0;
        for(int q=0;q<mesh.quadCount();q++){int offset=q*192;if(vertices.get(offset+29)!=127)continue;upQuads++;boolean lit=true;for(int v=0;v<6;v++)lit&=(vertices.getShort(offset+v*32+26)&65535)==240;if(lit)sky15Quads++;}
        evidence.measured.put("actualAcceptedFloorMeshLight",Map.of("quads",mesh.quadCount(),"topFaces",upQuads,"topFacesSky15",sky15Quads,"vertexBytes",vertices.limit(),"scope","Actual accepted world-cache vertices, not a second model bake; Ao/lightmap response remain approximate"));evidence.save();check(upQuads==169&&sky15Quads==169,"Native floor top vertices used opaque interior light instead of observed sky15");
        Path file=evidence.directory.resolve("screenshots/native-floor-light-fbo.png");Files.createDirectories(file.getParent());var finished=new CompletableFuture<Void>();ctx.runOnClient(mc->Screenshot.takeScreenshot(player.viewport().ownTarget(),image->{try(image){image.writeToFile(file);finished.complete(null);}catch(Throwable failure){finished.completeExceptionally(failure);}}));await(ctx,finished);var image=javax.imageio.ImageIO.read(file.toFile());check(image!=null,"Actual floor FBO PNG missing");
        var camera=ctx.computeOnClient(mc->player.cameraSnapshot());var origin=ctx.computeOnClient(mc->player.renderOrigin());var owned=new dev.expertpvp.replay.p0.ReplayCamera(256,-128,256,512);owned.pose(camera.x(),camera.y(),camera.z(),camera.yaw(),camera.pitch(),camera.fov());var projection=owned.viewProjection(image.getWidth()/(float)image.getHeight());var samples=new ArrayList<Map<String,Object>>();var gray=new ArrayList<Integer>();
        for(int x=-5;x<=5;x++)for(int z=-5;z<=5;z++){var p=new org.joml.Vector4f((float)(x+.5-origin.x()),(float)(70.005-origin.y()),(float)(z+.5-origin.z()),1);projection.transform(p);if(p.w<=0)continue;int px=(int)((p.x/p.w+1)*.5*image.getWidth()),py=(int)((1-p.y/p.w)*.5*image.getHeight());if(px<2||py<2||px>=image.getWidth()-2||py>=image.getHeight()-2)continue;int rgb=image.getRGB(px,py),r=(rgb>>>16)&255,g=(rgb>>>8)&255,b=rgb&255;boolean neutral=Math.max(r,Math.max(g,b))-Math.min(r,Math.min(g,b))<=16;if(neutral)gray.add((r+g+b)/3);samples.add(Map.of("world",List.of(x+.5,70.005,z+.5),"pixel",List.of(px,py),"rgb",List.of(r,g,b),"neutral",neutral));}
        Collections.sort(gray);int median=gray.isEmpty()?0:gray.get(gray.size()/2);evidence.measured.put("nativeFloorPixels",Map.of("png","screenshots/native-floor-light-fbo.png","sha256",sha(file),"projectedPoints",samples,"neutralSamples",gray.size(),"medianNeutralChannel",median,"minimumMedian",45,"scope","Literal top-floor positions projected into actual owned FBO; excludes coloured player occlusion. This is a brightness regression, not a full vanilla lightmap-fidelity claim."));evidence.save();check(gray.size()>=40&&median>=45,"Recorded skylight15 floor remains black in actual frame: samples"+gray.size()+" median"+median);
    }
    private void settled(ClientGameTestContext ctx){ctx.waitFor(mc->{var modules=app.matchModules().diagnostics();var storage=app.replayStorage().diagnostics();return !app.matchModules().recording().busy()&&modules.summariesPending()==0&&modules.segmentsPending()==0&&storage.active()==0&&storage.queued()==0&&storage.retirements()==0;},1200);}
    private static void require(boolean value,String message)throws IOException{if(!value)throw new IOException(message);}
    private static <T>T await(ClientGameTestContext ctx,CompletableFuture<T> future)throws Exception{ctx.waitFor(mc->future.isDone(),1200);return future.get(1,TimeUnit.SECONDS);}
    private static String sha(Path path)throws Exception{try(var input=Files.newInputStream(path)){var hash=MessageDigest.getInstance("SHA-256");byte[] bytes=new byte[65536];for(int read;(read=input.read(bytes))>=0;)if(read>0)hash.update(bytes,0,read);return HexFormat.of().formatHex(hash.digest());}}
}
