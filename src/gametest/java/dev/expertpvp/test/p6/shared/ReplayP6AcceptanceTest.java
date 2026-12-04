package dev.expertpvp.test.p6.shared;

import com.google.gson.GsonBuilder;
import com.mojang.authlib.GameProfile;
import com.mojang.datafixers.util.Pair;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.InactivityFpsLimit;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.input.MouseButtonInfo;
import dev.expertpvp.test.p6.shared.mixin.ReplayP6MouseAccess;
import net.minecraft.core.BlockPos;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.*;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.phys.Vec3;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.CompletableFuture;

/** Same native arena, input and wall-frame probe for both revisions. No production classes are referenced. */
public final class ReplayP6AcceptanceTest implements ClientModInitializer,FabricClientGameTest {
    public static final UUID SELF=UUID.fromString("4f2e7230-e68b-45da-b651-c521b3f2685f");
    public static final UUID OPPONENT=UUID.fromString("ba37653b-2693-447b-8bf2-6f8e045a19d2");
    public static final String ACCEPTED="P6 ACCEPTED", START="P6 START", ROUND_END="P6 ROUND END", END="P6 END";
    private static final String NETWORK_SYNC_PROPERTY="fabric.client.gametest.disableNetworkSynchronizer";
    private static final int REMOTE_ID=2_060_001;
    private static final long SEED=0x5036_2026_1118L;
    private static volatile Session active;
    private static boolean registered;
    private static final class Session {
        final ClientGameTestContext context;
        final MinecraftServer server;
        final long inputHorizonTicks;
        final long[] scratch=new long[ReplayP6Samples.BRIDGE_FIELDS.size()];
        final long[] prefixHashes=new long[4000];
        static final int ACTION_LIMIT=16384;
        final ReplayP6ActionQueue inputQueue=new ReplayP6ActionQueue(1024);
        final ReplayP6ActionQueue.Cursor actionCursor=new ReplayP6ActionQueue.Cursor();
        final long[] inputTicks=new long[ACTION_LIMIT],inputScheduledTicks=new long[ACTION_LIMIT],inputActualTicks=new long[ACTION_LIMIT],inputTimes=new long[ACTION_LIMIT];
        final int[] inputOrdinals=new int[ACTION_LIMIT];
        final byte[] inputButtons=new byte[ACTION_LIMIT],inputActions=new byte[ACTION_LIMIT],inputOutside=new byte[ACTION_LIMIT];
        final long[] intendedTicks=new long[ACTION_LIMIT],intendedTimes=new long[ACTION_LIMIT];
        final byte[] intendedButtons=new byte[ACTION_LIMIT],intendedActions=new byte[ACTION_LIMIT];
        ServerPlayer remote;Connection remoteConnection;
        volatile long ticks,measurementTicks,blockCommits,physicalPresses;
        volatile boolean measureRequested,measurementStarted,freezeRequested,stop,failed;
        volatile long stimulusFrozenAtNs;
        volatile long serverCallbacks,measurementBaseCallback;
        volatile boolean warmupInputPaused,warmupInputPausedAcknowledged;
        volatile String failure="";
        long hash=0xcbf29ce484222325L,inputHash=0xcbf29ce484222325L;
        int prefixes,inputCount,intendedCount,warmupOrdinal;
        long measuredPresses,outsidePresses,maxInputLatency;
        long xUnits=2*4096,zUnits=6*4096;
        Session(ClientGameTestContext context,MinecraftServer server,int seconds){this.context=context;this.server=server;this.inputHorizonTicks=seconds*20L-2;}
        void hash(long value){hash=(hash^value)*0x100000001b3L;}
        void clientTick(Minecraft mc){
            ReplayP6Samples samples=ReplayP6Samples.active();if(samples==null||stop||mc.player==null||mc.level==null)return;
            try{
                int delivered=0;
                while(inputQueue.poll(actionCursor)){
                    if(++delivered>128)throw new AssertionError("Input backlog exceeds bounded drain");
                    long now=System.nanoTime(),actualTick=serverCallbacks-measurementBaseCallback;boolean outside=!samples.measuring();
                    if(actionCursor.measured){
                        if(inputCount==ACTION_LIMIT)throw new AssertionError("Actual input action trace overflow");
                        if(actionCursor.ordinal!=inputCount)throw new AssertionError("Lost/reordered native action ordinal");
                        int i=inputCount++;inputTicks[i]=measurementTicks;inputScheduledTicks[i]=actionCursor.scheduledTick;inputActualTicks[i]=actualTick;inputTimes[i]=now;inputOrdinals[i]=actionCursor.ordinal;inputButtons[i]=(byte)actionCursor.button;inputActions[i]=(byte)actionCursor.action;inputOutside[i]=(byte)(outside?1:0);
                        long latency=actualTick-actionCursor.scheduledTick;maxInputLatency=Math.max(maxInputLatency,latency);
                        if(actionCursor.action==1){physicalPresses++;if(outside)outsidePresses++;else measuredPresses++;inputHash=(inputHash^actionCursor.scheduledTick^((long)actionCursor.button<<32))*0x100000001b3L;}
                    }
                    // Every queued native press/release is delivered exactly once, including explicit end-boundary tails.
                    mouse(mc,actionCursor.button,actionCursor.action);
                }
                if(!freezeRequested)samples.sample(measurementTicks,scratch);
            }catch(Throwable error){failed=true;failure=error.toString();}
        }
        void schedule(long tick,int button,int action){
            boolean measured=measurementStarted;if(freezeRequested)return;int ordinal=measured?intendedCount:warmupOrdinal++;
            if(measured){if(intendedCount==ACTION_LIMIT)throw new AssertionError("Scheduled input action trace overflow");int i=intendedCount++;intendedTicks[i]=tick;intendedTimes[i]=System.nanoTime();intendedButtons[i]=(byte)button;intendedActions[i]=(byte)action;}
            if(!inputQueue.offer(tick,ordinal,button,action,measured))throw new AssertionError("Server-to-client native input queue overflow");
        }
        void serverTick(MinecraftServer actual){
            if(actual!=server||stop||remote==null)return;
            try{
                serverCallbacks++;
                if(freezeRequested){if(stimulusFrozenAtNs==0)stimulusFrozenAtNs=System.nanoTime();return;}
                ServerPlayer self=actual.getPlayerList().getPlayers().getFirst();
                if(measureRequested&&!measurementStarted){
                    // Warmup duration can end at either parity. Reset the native pre-state before counted tick0.
                    for(int i=0;i<20;i++)self.level().setBlock(new BlockPos(-2+i%5,70,9+i/5),((i&1)==0?Blocks.AIR:Blocks.STONE).defaultBlockState(),3);
                    xUnits=2*4096;zUnits=6*4096;remote.setPos(2,70,6);self.setHealth(20);
                    self.connection.send(ClientboundTeleportEntityPacket.teleport(REMOTE_ID,new PositionMoveRotation(new Vec3(2,70,6),Vec3.ZERO,0,0),Set.of(),true));
                    measurementBaseCallback=serverCallbacks;measurementStarted=true;measurementTicks=0;blockCommits=0;prefixes=0;hash=0xcbf29ce484222325L;say(self,ACCEPTED);
                }
                long tick=measurementStarted?measurementTicks:ticks;
                if((!warmupInputPaused&&!measurementStarted)||(measurementStarted&&tick>=10&&tick<=inputHorizonTicks)){if(tick%10==0)schedule(tick,0,1);if(tick%10==1)schedule(tick,0,0);if(tick%40==20)schedule(tick,1,1);if(tick%40==21)schedule(tick,1,0);}
                else warmupInputPausedAcknowledged=true;
                if(measurementStarted&&tick==1)say(self,START);
                if(measurementStarted&&tick>1&&tick%600==0)say(self,ROUND_END);
                if(measurementStarted&&tick>2&&tick%600==1)say(self,"P6 ROUND "+(tick/600+1));
                // Quantized triangular path: exact native relative packets, no AI or random physics.
                long desiredX=(2*4096L)+((tick%160<80?tick%80:80-tick%80)*64);
                long desiredZ=6*4096L;short dx=(short)(desiredX-xUnits),dz=(short)(desiredZ-zUnits);xUnits=desiredX;zUnits=desiredZ;
                float yaw=(tick%160)*2.25f;remote.setPos(xUnits/4096d,70,zUnits/4096d);remote.setYRot(yaw);remote.setYHeadRot(yaw+15);
                self.connection.send(new ClientboundMoveEntityPacket.PosRot(REMOTE_ID,dx,(short)0,dz,Mth.packDegrees(yaw),(byte)0,true));
                self.connection.send(new ClientboundRotateHeadPacket(remote,Mth.packDegrees(yaw+15)));
                hash(tick);hash(xUnits);hash(zUnits);hash(Mth.packDegrees(yaw));
                for(int i=0;i<20;i++){
                    int x=-2+i%5,z=9+i/5;boolean solid=((tick+i)&1)==0;
                    boolean changed=self.level().setBlock(new BlockPos(x,70,z),(solid?Blocks.STONE:Blocks.AIR).defaultBlockState(),3);
                    if(measurementStarted&&changed)blockCommits++;hash(i);hash(solid?1:0);hash(changed?1:0);
                }
                if(tick%40==0){
                    boolean alternate=tick%80==0;ItemStack main=new ItemStack(alternate?Items.DIAMOND_SWORD:Items.IRON_AXE);ItemStack off=new ItemStack(Items.SHIELD);
                    remote.setItemSlot(EquipmentSlot.MAINHAND,main);remote.setItemSlot(EquipmentSlot.OFFHAND,off);
                    self.connection.send(new ClientboundSetEquipmentPacket(REMOTE_ID,List.of(Pair.of(EquipmentSlot.MAINHAND,main.copy()),Pair.of(EquipmentSlot.OFFHAND,off.copy()))));
                    self.connection.send(new ClientboundAnimatePacket(remote,0));hash(alternate?1:2);
                }
                if(tick%100==0){float hp=tick%200==0?20:17;self.setHealth(hp);self.connection.send(new ClientboundSetHealthPacket(hp,20,5));hash((long)hp);}
                if(measurementStarted){measurementTicks++;if(measurementTicks%20==0){if(prefixes>=prefixHashes.length)throw new AssertionError("Stimulus prefix overflow");prefixHashes[prefixes++]=hash;}}
                ticks++;
            }catch(Throwable error){failed=true;failure=error.toString();}
        }
    }
    @Override public void onInitializeClient(){
        if(registered)return;registered=true;
        ServerTickEvents.END_SERVER_TICK.register(server->{Session session=active;if(session!=null)session.serverTick(server);});
        ClientTickEvents.END_CLIENT_TICK.register(mc->{Session session=active;if(session!=null)session.clientTick(mc);});
    }
    @Override public void runTest(ClientGameTestContext ctx){
        if(!Boolean.getBoolean("expertpvp.p6.enabled"))return;
        Path out=Path.of(System.getProperty("expertpvp.evidence","evidence")).resolve("replay-p6");
        Map<String,Object> report=new LinkedHashMap<>();TestSingleplayerContext world=null;Session session=null;ReplayP6Samples samples=null;
        String variant=System.getProperty("expertpvp.p6.mode","baseline");boolean soak=Boolean.getBoolean("expertpvp.p6.soak"),profile=Boolean.getBoolean("expertpvp.p6.profile");
        boolean networkSynchronizerDisabled=System.getProperty(NETWORK_SYNC_PROPERTY)!=null;
        int warmup=Integer.getInteger("expertpvp.p6.warmupSeconds",60),seconds=Integer.getInteger("expertpvp.p6.measureSeconds",soak?1800:120);
        int fps=Integer.getInteger("expertpvp.p6.fps",soak?144:260),cycle=Integer.getInteger("expertpvp.p6.cycle",1),order=Integer.getInteger("expertpvp.p6.order",1);
        String run=System.getProperty("expertpvp.p6.runId","unassigned");
        try{
            if(!Set.of("baseline","00","10","01","11").contains(variant)||warmup<1||warmup>120||cycle<1||order<1||order>4||!run.matches("[A-Za-z0-9_.-]{1,100}"))throw new IllegalArgumentException("Invalid P6 flags");
            report.put("run_id",run);report.put("variant",variant);report.put("cycle",cycle);report.put("order",order);report.put("phase",soak?"soak":profile?"profile":"benchmark");
            report.put("networkSynchronizerDisabled",networkSynchronizerDisabled);
            report.put("networkSynchronizationMode",networkSynchronizerDisabled?"FABRIC_NATIVE_ASYNC_PACKET_TASKS":"FABRIC_FORCED_PACKET_TASK_SEQUENCING");
            report.put("networkSchedulingScope","Official Fabric QA property presence disables only forced packet-task synchronization. Fabric tick/test Phaser barriers and catch-up clamp remain. This is not fully vanilla scheduling; independent server-prefix/native-action/closed-journal checks remain mandatory.");
            if(!networkSynchronizerDisabled)throw new IllegalArgumentException("P6 plan v5 requires the explicit shared QA async packet-task mode on every baseline/current/profile/soak run");
            report.put("scope","QA deterministic native duel arena. Wall frames are not GPU timings. Probe buffers and instrumentation are separate from production managed reservations. No forced GC or probe IO occurs inside the measurement window.");
            report.put("actualArtifactReceipts",List.of(modReceipt("expertpvp-p6-common",System.getProperty("expertpvp.p6.commonProbeSha256","UNSUPPLIED")),modReceipt("expertpvp",System.getProperty("expertpvp.p6.productionJarSha256","UNSUPPLIED"))));
            world=ctx.worldBuilder().adjustSettings(settings->{settings.setSeed(Long.toString(SEED));settings.getGameRules().set(GameRules.NATURAL_HEALTH_REGENERATION,false,null);settings.getGameRules().set(GameRules.RANDOM_TICK_SPEED,0,null);}).create();final TestSingleplayerContext arena=world;
            ctx.runOnClient(mc->{
                if(!mc.player.getUUID().equals(SELF))throw new AssertionError("P6 self UUID must be launch-fixed; actual "+mc.player.getUUID());
                mc.options.guiScale().set(2);mc.getWindow().setWindowed(1280,720);mc.options.enableVsync().set(false);mc.options.framerateLimit().set(fps);
                mc.options.inactivityFpsLimit().set(InactivityFpsLimit.MINIMIZED);mc.options.renderDistance().set(5);mc.options.simulationDistance().set(5);mc.options.pauseOnLostFocus=false;mc.options.hideGui=false;mc.resizeDisplay();mc.setScreen(null);
            });
            session=arena.getServer().computeOnServer(server->prepare(ctx,server,seconds));active=session;
            ctx.waitFor(mc->mc.player!=null&&mc.player.getY()>69&&mc.player.getY()<71&&mc.level.getEntity(REMOTE_ID)!=null,600);
            arena.getClientWorld().waitForChunksRender();ctx.runOnClient(mc->{mc.player.setYRot(0);mc.player.setXRot(-8);});
            var configured=ctx.computeOnClient(mc->ReplayP6Samples.bridge().configure(mc.player.getUUID(),OPPONENT));ctx.waitFor(mc->configured.isDone(),1200);configured.join();
            samples=ctx.computeOnClient(mc->new ReplayP6Samples(seconds,profile));final ReplayP6Samples probe=samples;final Session fixture=session;
            ctx.runOnClient(mc->{probe.whenMeasurementEnds(()->fixture.freezeRequested=true);probe.calibrate();ReplayP6Samples.bridge().calibrate(probe);probe.startWarmup();});
            ctx.waitFor(mc->fixture.failed||System.nanoTime()-probe.warmupStartNs()>=warmup*1_000_000_000L,(warmup+60)*20);
            if(fixture.failed)throw new AssertionError(fixture.failure);
            fixture.warmupInputPaused=true;ctx.waitFor(mc->fixture.failed||fixture.warmupInputPausedAcknowledged&&fixture.inputQueue.size()==0,100);
            if(fixture.failed)throw new AssertionError(fixture.failure);
            ctx.runOnClient(mc->{mouse(mc,0,0);mouse(mc,1,0);});
            report.put("warmSceneScreenshot",shot(ctx,out,"warm-scene"));
            ctx.runOnClient(mc->{if(mc.screen!=null||mc.options.hideGui||mc.getOverlay()!=null)throw new AssertionError("Benchmark requires visible gameplay/HUD");probe.arm();});
            ctx.waitFor(mc->probe.measurementStartNs()!=0,100);
            arena.getServer().runOnServer(server->fixture.measureRequested=true);
            ctx.waitFor(mc->fixture.failed||probe.complete(),(seconds+120)*20);
            if(fixture.failed)throw new AssertionError(fixture.failure);
            probe.verify();ctx.runOnClient(mc->ReplayP6Samples.bridge().verify());
            ctx.waitFor(mc->fixture.failed||fixture.stimulusFrozenAtNs!=0&&fixture.inputQueue.size()==0,100);
            if(fixture.failed)throw new AssertionError(fixture.failure);
            report.put("finalSceneScreenshot",shot(ctx,out,"final-scene"));
            report.putAll(probe.manifest());report.put("warmupSeconds",warmup);report.put("measureSeconds",seconds);
            long arenaArrayBytes=4000L*Long.BYTES+Session.ACTION_LIMIT*(6L*Long.BYTES+Integer.BYTES+5L*Byte.BYTES)+fixture.inputQueue.arrayBytes()+(long)ReplayP6Samples.BRIDGE_FIELDS.size()*Long.BYTES;
            report.put("probeFrameTickSampleArrayBytes",probe.probeBytes());report.put("probeArenaInputArrayBytes",arenaArrayBytes);report.put("probeArrayBytes",probe.probeBytes()+arenaArrayBytes);
            report.put("scene",Map.of("seed",SEED,"self",SELF,"opponent",OPPONENT,"remoteNetworkId",REMOTE_ID,"floor","stone33x33@y69","blockAttemptsPerServerTick",20,"dynamicEntityCount",2,"noAi",true,"gameRules",Map.of("naturalHealthRegeneration",false,"randomTickSpeed",0)));
            report.put("resolution",List.of(1280,720));report.put("guiScale",2);report.put("fpsLimit",fps);report.put("fpsLimitIsUnlimited",fps==260);report.put("fpsPolicy",fps==260?"Minecraft 260 option is the intentional unlimited sentinel":"Actual Minecraft finite frame limiter option");report.put("vsync",false);report.put("renderDistance",5);report.put("simulationDistance",5);
            report.put("java",System.getProperty("java.runtime.version"));report.put("jvmArguments",java.lang.management.ManagementFactory.getRuntimeMXBean().getInputArguments());
            report.put("comparisonJvmArguments",java.lang.management.ManagementFactory.getRuntimeMXBean().getInputArguments().stream().map(ReplayP6AcceptanceTest::comparisonFlag).filter(Objects::nonNull).toList());
            report.put("jarSha256",System.getProperty("expertpvp.p6.productionJarSha256","UNSUPPLIED"));report.put("commonProbeSha256",System.getProperty("expertpvp.p6.commonProbeSha256","UNSUPPLIED"));report.put("sourceFingerprint",System.getProperty("expertpvp.p6.sourceFingerprint","UNSUPPLIED"));
            report.put("candidate",ctx.computeOnClient(mc->ReplayP6Samples.bridge().diagnostics()));
            arena.getServer().runOnServer(server->{fixture.stop=true;say(server.getPlayerList().getPlayers().getFirst(),END);});
            ctx.waitFor(mc->ReplayP6Samples.bridge().settled(),2400);
            report.put("candidateAfterSeal",ctx.computeOnClient(mc->ReplayP6Samples.bridge().diagnostics()));
            Map<String,Object> stimulus=new LinkedHashMap<>();stimulus.put("seed",SEED);stimulus.put("schema",1);stimulus.put("measurementServerTicks",fixture.measurementTicks);stimulus.put("stimulusFrozenAtNs",fixture.stimulusFrozenAtNs);stimulus.put("blockCommits",fixture.blockCommits);stimulus.put("actualPhysicalPresses",fixture.physicalPresses);stimulus.put("serverChecksumUnsigned",Long.toUnsignedString(fixture.hash));stimulus.put("inputChecksumUnsigned",Long.toUnsignedString(fixture.inputHash));
            stimulus.put("oneSecondPrefixHashes",Arrays.stream(Arrays.copyOf(fixture.prefixHashes,fixture.prefixes)).mapToObj(Long::toUnsignedString).toList());
            var intended=new ArrayList<Map<String,Object>>();for(int i=0;i<fixture.intendedCount;i++)intended.add(Map.of("ordinal",i,"serverTick",fixture.intendedTicks[i],"button",fixture.intendedButtons[i],"action",fixture.intendedActions[i],"atNs",fixture.intendedTimes[i]));
            var delivered=new ArrayList<Map<String,Object>>();var presses=new ArrayList<Map<String,Object>>();for(int i=0;i<fixture.inputCount;i++){delivered.add(Map.of("ordinal",fixture.inputOrdinals[i],"scheduledServerTick",fixture.inputScheduledTicks[i],"actualServerTick",fixture.inputActualTicks[i],"serverTick",fixture.inputTicks[i],"button",fixture.inputButtons[i],"action",fixture.inputActions[i],"atNs",fixture.inputTimes[i],"latencyServerTicks",fixture.inputActualTicks[i]-fixture.inputScheduledTicks[i],"outsideMeasurement",fixture.inputOutside[i]!=0));if(fixture.inputActions[i]==1)presses.add(Map.of("serverTick",fixture.inputTicks[i],"scheduledServerTick",fixture.inputScheduledTicks[i],"button",fixture.inputButtons[i],"outsideMeasurement",fixture.inputOutside[i]!=0));}
            stimulus.put("inputTraceSchema",3);stimulus.put("inputFirstScheduledTick",10);stimulus.put("inputQuietTailTicks",2);stimulus.put("inputScheduleEndInclusive",fixture.inputHorizonTicks);stimulus.put("scheduledInputActions",intended);stimulus.put("actualInputActions",delivered);stimulus.put("actualInputPresses",presses);stimulus.put("measuredPhysicalPresses",fixture.measuredPresses);stimulus.put("outsideWindowPhysicalPresses",fixture.outsidePresses);stimulus.put("inputQueuePeakActions",fixture.inputQueue.peak());stimulus.put("inputQueuePendingAtReport",fixture.inputQueue.size());stimulus.put("maxInputLatencyServerTicks",fixture.maxInputLatency);stimulus.put("inputAllActionsDelivered",fixture.intendedCount==fixture.inputCount);stimulus.put("inputLatencyMatched",fixture.maxInputLatency<=2);stimulus.put("inputRoute","Bounded SPSC server-scheduled native PRESS/RELEASE, delivered exactly once via official MouseHandler.onButton on client owner. Actual delivery times remain explicit; end-boundary tails are flagged outsideMeasurement, never backdated.");
            requireInputComplete(fixture);
            String plan="P6-v5|seed="+SEED+"|self="+SELF+"|remote="+OPPONENT+"|floor33|20blocks/tick|triangle160|equipment40|health100|round600|mouse10/40-SPSC-all-actions-first10-quiettail2|naturalregen0|randomticks0|fabricPacketTasks=async|tickTestBarriers=retained|catchUpClamp=retained";
            stimulus.put("planSha256",HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(plan.getBytes(StandardCharsets.UTF_8))));report.put("stimulus",stimulus);
            samples.write(out,run,variant,cycle,order);Files.writeString(out.resolve("stimulus.json"),new GsonBuilder().setPrettyPrinting().create().toJson(stimulus));
            report.put("status","PASS_EXECUTED_MEASUREMENT");
        }catch(Throwable error){report.put("status","FAIL");report.put("fatal",error.toString());var stack=new java.io.StringWriter();error.printStackTrace(new java.io.PrintWriter(stack));report.put("fatalStack",stack.toString());if(samples!=null){report.put("partialMeasurement",samples.manifest());if(samples.complete())try{samples.write(out,run,variant,cycle,order);report.put("rawCompletedMeasurementPreservedAfterFailure",true);}catch(Exception preservation){report.put("rawPreservationFailure",preservation.toString());}}}
        finally{
            Session cleanup=session;active=null;
            try{ctx.runOnClient(mc->{mouse(mc,0,0);mouse(mc,1,0);ReplayP6Samples.bridge().close();ReplayP6Samples.detach();});}catch(Throwable error){report.put("cleanupFailure",error.toString());report.put("status","FAIL");}
            if(world!=null){try{world.getServer().runOnServer(server->{if(cleanup!=null&&cleanup.remoteConnection!=null){cleanup.remote.getTextFilter().leave();cleanup.remoteConnection.disconnect(Component.literal("P6 fixture finished"));}});world.close();}catch(Throwable error){report.put("worldCleanupFailure",error.toString());report.put("status","FAIL");}}
            try{Files.createDirectories(out);Files.writeString(out.resolve("results.json"),new GsonBuilder().setPrettyPrinting().serializeNulls().create().toJson(report));}catch(Exception error){throw new IllegalStateException("Cannot write P6 result",error);}
        }
        if(!"PASS_EXECUTED_MEASUREMENT".equals(report.get("status")))throw new AssertionError("P6 failed: "+out.resolve("results.json"));
    }
    private static Session prepare(ClientGameTestContext ctx,MinecraftServer server,int seconds){
        if(!server.isSameThread()||!server.isSingleplayer())throw new IllegalStateException("Controlled server owner required");
        ServerPlayer self=server.getPlayerList().getPlayers().getFirst();Session s=new Session(ctx,server,seconds);
        for(int x=-16;x<=16;x++)for(int z=-16;z<=16;z++){self.level().setBlock(new BlockPos(x,69,z),Blocks.STONE.defaultBlockState(),3);for(int y=70;y<74;y++)self.level().setBlock(new BlockPos(x,y,z),Blocks.AIR.defaultBlockState(),2);}
        self.setGameMode(net.minecraft.world.level.GameType.ADVENTURE);self.setHealth(20);self.getFoodData().setFoodLevel(20);self.setItemSlot(EquipmentSlot.MAINHAND,new ItemStack(Items.DIAMOND_SWORD));self.setItemSlot(EquipmentSlot.OFFHAND,new ItemStack(Items.SHIELD));self.connection.teleport(.5,70,.5,0,-8);
        GameProfile profile=new GameProfile(OPPONENT,"P6_Opponent");s.remote=new ServerPlayer(server,self.level(),profile,ClientInformation.createDefault());s.remoteConnection=new Connection(PacketFlow.SERVERBOUND);
        new ServerGamePacketListenerImpl(server,s.remoteConnection,s.remote,CommonListenerCookie.createInitial(profile,false));s.remote.setId(REMOTE_ID);s.remote.setPos(2,70,6);s.remote.setNoGravity(true);
        self.connection.send(ClientboundPlayerInfoUpdatePacket.createPlayerInitializing(List.of(s.remote)));
        self.connection.send(new ClientboundAddEntityPacket(REMOTE_ID,OPPONENT,2,70,6,0,0,EntityType.PLAYER,0,Vec3.ZERO,0));
        return s;
    }
    private static void say(ServerPlayer self,String text){self.connection.send(new ClientboundSystemChatPacket(Component.literal(text),false));}
    private static void mouse(Minecraft mc,int button,int action){((ReplayP6MouseAccess)mc.mouseHandler).p6$button(mc.getWindow().handle(),new MouseButtonInfo(button,0),action);}
    private static void requireInputComplete(Session s){
        if(s.intendedCount!=s.inputCount||s.inputQueue.size()!=0)throw new AssertionError("Native input queue lost actions");
        int expected=0;for(long tick=10;tick<=s.inputHorizonTicks;tick++){if(tick%10==0)expected=expectedAction(s,expected,tick,0,1);if(tick%10==1)expected=expectedAction(s,expected,tick,0,0);if(tick%40==20)expected=expectedAction(s,expected,tick,1,1);if(tick%40==21)expected=expectedAction(s,expected,tick,1,0);}
        if(expected!=s.intendedCount)throw new AssertionError("Extra scheduled native input action");
    }
    private static int expectedAction(Session s,int ordinal,long tick,int button,int action){if(ordinal>=s.intendedCount||s.intendedTicks[ordinal]!=tick||s.intendedButtons[ordinal]!=button||s.intendedActions[ordinal]!=action)throw new AssertionError("Incomplete predetermined native input horizon at ordinal "+ordinal);return ordinal+1;}
    private static String comparisonFlag(String flag){
        if(flag.equals("-D"+NETWORK_SYNC_PROPERTY)||flag.startsWith("-D"+NETWORK_SYNC_PROPERTY+"="))return flag;
        if(flag.startsWith("-Xms")||flag.startsWith("-Xmx")||flag.startsWith("-Xss"))return flag;
        if(!flag.startsWith("-XX:")||flag.startsWith("-XX:ErrorFile=")||flag.startsWith("-XX:HeapDumpPath="))return null;
        if(flag.startsWith("-XX:StartFlightRecording=")||flag.startsWith("-XX:FlightRecorderOptions=")){
            int separator=flag.indexOf('=');String prefix=flag.substring(0,separator+1);
            return prefix+String.join(",",Arrays.stream(flag.substring(separator+1).split(",")).filter(part->!part.startsWith("filename=")&&!part.startsWith("name=")&&!part.startsWith("repository=")).toList());
        }
        return flag;
    }
    private static Map<String,Object> shot(ClientGameTestContext ctx,Path out,String name)throws Exception{
        Files.createDirectories(out);
        var pending=ctx.computeOnClient(mc->{
            if(ReplayP6Samples.active()!=null&&ReplayP6Samples.active().measuring())throw new AssertionError("Screenshot requested during measurement");
            long begin=System.nanoTime();var future=new CompletableFuture<Map<String,Object>>();
            Screenshot.takeScreenshot(mc.getMainRenderTarget(),image->{
                try(image){
                    if(ReplayP6Samples.active()!=null&&ReplayP6Samples.active().measuring())throw new AssertionError("Screenshot callback crossed into measurement");
                    image.writeToFile(out.resolve(name+".png"));
                    future.complete(Map.of("file",name+".png","captureBeginMonotonicNs",begin,"captureEndMonotonicNs",System.nanoTime(),"outsideMeasurement",true,"width",image.getWidth(),"height",image.getHeight()));
                }catch(Throwable error){future.completeExceptionally(error);}
            });return future;
        });
        ctx.waitFor(mc->pending.isDone(),600);return pending.join();
    }
    /** Metadata only: opening the actual external mod artifact does not resolve or initialize any production class. */
    private static Map<String,Object> modReceipt(String id,String expected)throws Exception{
        var mod=FabricLoader.getInstance().getModContainer(id).orElseThrow(()->new AssertionError("Missing QA input mod "+id));
        var paths=mod.getOrigin().getPaths();if(paths.size()!=1||!Files.isRegularFile(paths.getFirst(),java.nio.file.LinkOption.NOFOLLOW_LINKS))throw new AssertionError("P6 requires one ordinary immutable JAR for "+id);
        Path path=paths.getFirst();var digest=MessageDigest.getInstance("SHA-256");byte[] scratch=new byte[65536];try(var input=Files.newInputStream(path)){int count;while((count=input.read(scratch))!=-1)digest.update(scratch,0,count);}
        String actual=HexFormat.of().formatHex(digest.digest());if(expected.matches("[0-9a-f]{64}")&&!expected.equals(actual))throw new AssertionError("Actual artifact SHA differs from runner receipt for "+id);
        return Map.of("modId",id,"actualPath",path.toAbsolutePath().toString(),"actualBytes",Files.size(path),"actualSha256",actual,"runnerSha256",expected,"verifiedBeforeWarmup",true);
    }
}
