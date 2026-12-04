package dev.expertpvp.test.p6.candidate;

import dev.expertpvp.core.ExpertPvPClient;
import dev.expertpvp.duel.*;
import dev.expertpvp.duel.lifecycle.LifecycleEvent;
import dev.expertpvp.modules.*;
import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.storage.*;
import dev.expertpvp.test.p6.shared.ReplayP6AcceptanceTest;
import dev.expertpvp.test.p6.shared.ReplayP6Samples;
import dev.expertpvp.test.p6.candidate.mixin.ReplayP6GpuAccess;
import net.fabricmc.api.ClientModInitializer;
import net.minecraft.client.Minecraft;
import java.util.*;
import java.util.concurrent.CompletableFuture;

/** Candidate-only composition. This class and all of its production descriptors are absent from the old-client JAR. */
public final class ReplayP6CandidateBridge implements ClientModInitializer,ReplayP6Samples.Bridge {
    private static final int MASK=ReplayP6Samples.MODULE+(System.getProperty("expertpvp.p6.mode","00").endsWith("1")?ReplayP6Samples.RECORDER:0);
    private static volatile long calibrationSink;
    private ExpertPvPClient app;
    private boolean analytics,recording;
    private UUID matchId;
    private CompletableFuture<Map<String,Object>> postSeal;
    private AutoCloseable lifecycleSubscription;
    @Override public void onInitializeClient(){ReplayP6Samples.installBridge(this);}
    @Override public CompletableFuture<?> configure(UUID self,UUID opponent){
        app=ExpertPvPClient.instance();String mode=System.getProperty("expertpvp.p6.mode","00");
        if(!Set.of("00","10","01","11").contains(mode))throw new IllegalArgumentException("Candidate bridge requires 00/10/01/11");
        analytics=mode.charAt(0)=='1';recording=mode.charAt(1)=='1';
        var profiles=new DuelProfiles();var profile=new ServerDuelProfile();profile.id="expertpvp-p6-native";profile.name="P6 deterministic native duel";profile.profileVersion=6;profile.addresses.addAll(List.of("singleplayer","qa.invalid"));profile.notification.sound=false;profile.notification.visual=false;profile.notification.rounds=false;
        rule(profile,"accepted",DuelEvent.Role.MATCH_ACCEPTED,ReplayP6AcceptanceTest.ACCEPTED,ServerDuelProfile.Match.EXACT).startsNewMatch=true;
        rule(profile,"start",DuelEvent.Role.MATCH_START,ReplayP6AcceptanceTest.START,ServerDuelProfile.Match.EXACT);
        rule(profile,"round",DuelEvent.Role.ROUND_START,"P6 ROUND {number}",ServerDuelProfile.Match.TEMPLATE);
        rule(profile,"round-end",DuelEvent.Role.ROUND_END,ReplayP6AcceptanceTest.ROUND_END,ServerDuelProfile.Match.EXACT);
        rule(profile,"end",DuelEvent.Role.MATCH_END,ReplayP6AcceptanceTest.END,ServerDuelProfile.Match.EXACT).outcome=LifecycleEvent.Outcome.WIN;
        profiles.servers.add(profile);app.duels().configure(profiles);
        app.duels().lifecycle().connect("qa.invalid",self,Minecraft.getInstance().player.getName().getString());
        app.duels().lifecycle().participants(List.of(new LifecycleEvent.Participant(self,"ExpertPvP_P6"),new LifecycleEvent.Participant(opponent,"P6_Opponent")));
        lifecycleSubscription=app.duels().lifecycle().subscribe(event->{
            if(event.kind()==LifecycleEvent.Kind.ACCEPTED||event.kind()==LifecycleEvent.Kind.MATCH_START)matchId=event.matchId();
            String kind=switch(event.kind()){case ACCEPTED->"startup-request";case ROUND_START,ROUND_END,MATCH_END->"boundary";default->null;};
            if(kind!=null)ReplayP6Samples.mark(kind,event.stamp().clientTickSeq());
        });
        var settings=app.moduleSettings().get();settings.analyticsEnabled=analytics;settings.recordingEnabled=recording;settings.autoOpenReview=false;
        settings.retention=ModuleSettings.Retention.DELETE_AFTER_REVIEW;settings.servers.clear();settings.cellsPerTick=4096;settings.entityTracks=64;
        app.config().get().duelEnabled=true;
        return app.applyModuleSettingsAsync(settings);
    }
    private static ServerDuelProfile.Rule rule(ServerDuelProfile p,String id,DuelEvent.Role role,String text,ServerDuelProfile.Match match){var rule=new ServerDuelProfile.Rule(DuelEvent.Source.SYSTEM,role,text,match);rule.id=id;p.rules.add(rule);return rule;}
    @Override public boolean matchReady(){var d=app.matchModules().diagnostics();return d.matchId()!=null&&d.analytics()==analytics&&d.recording()==recording;}
    @Override public void calibrate(ReplayP6Samples samples){if(Boolean.getBoolean("expertpvp.p6.profile")){samples.calibrateWrapped("wrapMethod0Arguments",ReplayP6CandidateBridge::calibration0);samples.calibrateWrapped("wrapMethod6Arguments",()->calibration6(1,2,3,4,null,null));}}
    public static void calibration0(){calibrationSink=1;}
    public static void calibration6(long first,long second,int third,int fourth,Object fifth,Object sixth){calibrationSink=first+second+third+fourth+(fifth==null?0:1)+(sixth==null?0:1);}
    @Override public void sample(long[] values){
        var m=app.matchModules().diagnostics();var d=app.matchModules().recording().diagnostics();var c=d.capture();
        values[ReplayP6Samples.CELLS]=c.totalCellsCopied();values[ReplayP6Samples.MAX_CELLS]=c.maxCellsCopiedPerTick();values[ReplayP6Samples.EVENTS]=c.eventsCaptured();values[ReplayP6Samples.BLOCKS]=c.blockEvents();
        values[ReplayP6Samples.QUEUE]=c.queueOwnedBytes();values[ReplayP6Samples.QUEUE_PEAK]=c.queuePeakBytes();values[ReplayP6Samples.MANAGED]=app.replayBudget().used();values[ReplayP6Samples.MANAGED_PEAK]=app.replayBudget().peak();
        values[ReplayP6Samples.GPU]=ReplayP6GpuAccess.p6$gpu();values[ReplayP6Samples.NATIVE]=ReplayP6GpuAccess.p6$nativeBytes();
        values[ReplayP6Samples.RECORDING]=m.recording()?1:0;values[ReplayP6Samples.ANALYTICS]=m.analytics()?1:0;values[ReplayP6Samples.OBSERVER]=m.observer()?1:0;
        values[ReplayP6Samples.COLLECTORS]=m.collectorsCreated();values[ReplayP6Samples.METRIC_RUNS]=m.metricRuns();values[ReplayP6Samples.PENDING_STORAGE]=m.segmentsPending();values[ReplayP6Samples.INTERNAL_CAPTURE_NS]=c.lastTickNanos();
        values[ReplayP6Samples.WORKER_FRAMES]=c.workerFrames();values[ReplayP6Samples.MODULE_CLIENT_TICK]=app.matchModules().currentClientTickSeq();values[ReplayP6Samples.NATIVE_HEALTH_READS]=m.nativeHealthReads();values[ReplayP6Samples.NATIVE_HANDLES]=app.replayStorage().diagnostics().nativeHandles();
    }
    @Override public void verify(){
        var m=app.matchModules().diagnostics();var d=app.matchModules().recording().diagnostics();var c=d.capture();
        check(m.matchId()!=null&&m.analytics()==analytics&&m.recording()==recording,"Requested consumers were not active during actual native match");
        check(m.observer()==(analytics||recording),"Observer activation differs from independent opt-ins");check(m.lastError().isBlank(),"Module error: "+m.lastError());
        check(analytics?m.collectorsCreated()==1:m.collectorsCreated()==0,"Analytics collector leaked/duplicated across modes");
        if(recording){check(c.eventsCaptured()>0&&c.blockEvents()>0&&c.totalCellsCopied()>0,"Native capture did not sample arena");check(c.failureReason().isEmpty()&&d.error().isEmpty(),"Capture failed: "+c.failureReason()+" / "+d.error());check(c.maxCellsCopiedPerTick()<=4096,"Strict cell cap exceeded");check(c.queuePeakBytes()<=8L*1024*1024,"Writer queue cap exceeded");}
        else check(c.eventsCaptured()==0&&c.workerFrames()==0&&c.totalCellsCopied()==0,"Replay work exists with Recording OFF");
        check(app.replayBudget().peak()<=96L*1024*1024,"Production managed cap exceeded");check(ReplayP6GpuAccess.p6$gpu()==0,"Gameplay benchmark created replay GPU allocations");
    }
    @Override public boolean settled(){
        var m=app.matchModules().diagnostics();if(app.duels().lifecycle().snapshot().active()||app.matchModules().recording().busy()||m.segmentsPending()!=0||m.summariesPending()!=0)return false;
        if(recording&&postSeal==null){
            var manifest=app.matchModules().manifest(matchId).orElseThrow(()->new AssertionError("Recording match lacks manifest"));var segments=List.copyOf(manifest.segments());
            check(!segments.isEmpty(),"Recording produced no physical segment");
            postSeal=app.replayStorage().executeBulk(context->{
                long gaps=0,events=0,frames=0,bytes=0;var sources=new ArrayList<Map<String,Object>>();
                for(var segment:segments){
                    var permit=context.acquireRead(segment.recordingId());
                    try(var reader=new EprjJournalReader(permit.path(),EprjLimits.DEFAULT,context.budget(),(confirmed,error)->{if(!confirmed)permit.retainCloseUncertain("P6 post-measurement validation reader close unconfirmed: "+error);})){
                        check(reader.status()==EprjJournalReader.Status.READY,"Capture journal not physically READY");
                        for(int i=0;i<reader.frameCount();i++){var frame=reader.readFrame(i);frames++;if(frame.payload() instanceof EventBatch batch)for(var timed:batch.events()){events++;if(timed.event() instanceof GapEvent)gaps++;}}
                        bytes+=reader.telemetry().fileBytes();sources.add(Map.of("recordingId",segment.recordingId(),"path",permit.path().toString(),"sha256",permit.expectedIdentity().sha256(),"publication",permit.publication().name()));
                    }
                }
                check(gaps==0,"Reference duel produced actual GAP events: "+gaps);
                return Map.<String,Object>of("actualGapEvents",gaps,"primaryEvents",events,"frames",frames,"bytes",bytes,"sources",sources,"guardedReadPermits",true);
            });
        }
        if(postSeal!=null){if(!postSeal.isDone())return false;postSeal.join();}
        var storage=app.replayStorage().diagnostics();return storage.active()==0&&storage.queued()==0&&storage.retirements()==0;
    }
    @Override public Map<String,Object> diagnostics(){
        Map<String,Object> result=new LinkedHashMap<>();result.put("modules",app.matchModules().diagnostics());result.put("recording",app.matchModules().recording().diagnostics());result.put("storage",app.replayStorage().diagnostics());
        result.put("selectedAnalytics",analytics);result.put("selectedRecording",recording);result.put("captureGapCounterDuringMeasurementAvailable",false);
        result.put("profileMixinsInstalled",Boolean.getBoolean("expertpvp.p6.profile"));if(postSeal!=null&&postSeal.isDone()&&!postSeal.isCompletedExceptionally())result.put("actualClosedJournalScan",postSeal.join());return result;
    }
    @Override public void close(){if(lifecycleSubscription!=null)try{lifecycleSubscription.close();}catch(Exception error){throw new IllegalStateException(error);}lifecycleSubscription=null;}
    private static void check(boolean value,String reason){if(!value)throw new AssertionError(reason);}
    public static int mask(){return MASK;}
}
