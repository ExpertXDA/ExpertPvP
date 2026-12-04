package dev.expertpvp.core;

import dev.expertpvp.i18n.UiText;
import dev.expertpvp.analytics.AnalyticsModel.*;
import dev.expertpvp.appearance.*;
import dev.expertpvp.duel.lifecycle.LifecycleEvent;
import dev.expertpvp.modules.*;
import dev.expertpvp.replay.model.EprjModel.Stamp;
import dev.expertpvp.review.*;
import dev.expertpvp.screens.*;
import dev.expertpvp.timeline.TimelineStamp;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import java.util.*;

/** Owns only menu decisions and small closed-match references. It never ticks a world or a camera. */
public final class ReplayUiCoordinator implements AutoCloseable {
    public record Entry(UUID matchId,boolean analytics,boolean recording,boolean partial,int rounds,boolean saved,boolean imported) {
        public Entry(UUID matchId,boolean analytics,boolean recording,boolean partial,int rounds){this(matchId,analytics,recording,partial,rounds,false,false);}
        public Entry(UUID matchId,boolean analytics,boolean recording,boolean partial,int rounds,boolean saved){this(matchId,analytics,recording,partial,rounds,saved,false);}
    }
    private record ClosedMatch(UUID id,TimelineStamp start,TimelineStamp end,String profileId,boolean autoOpen) { }
    private final ExpertPvPClient app;
    private final AutoCloseable subscription;
    private final LinkedHashMap<UUID,ClosedMatch> closedMatches=new LinkedHashMap<>();
    private final ReviewAnnotationStore annotations;
    private final ReplayStoredUi stored;
    private UUID openingId,pendingAuto;
    private TimelineStamp openingStamp;
    private CombatReviewScreen review;
    private boolean offered,closed,storageStartupChecked;
    private String status="";
    private final Set<java.util.concurrent.atomic.AtomicBoolean> transferCancellations=new HashSet<>();
    public void registerTransferCancellation(java.util.concurrent.atomic.AtomicBoolean cancellation){if(transferCancellations.size()>=4)throw new IllegalStateException(UiText.tr("expertpvp.ui.too_many_export_windows_9fbbec9a"));transferCancellations.add(cancellation);}
    public void unregisterTransferCancellation(java.util.concurrent.atomic.AtomicBoolean cancellation){transferCancellations.remove(cancellation);}
    private void cancelTransfers(){if(transferCancellations.isEmpty())return;for(var cancellation:transferCancellations)cancellation.set(true);transferCancellations.clear();Minecraft.getInstance().setScreen(null);}

    /** Install before the collectors: an accepted duel retires the viewer before capture admission. */
    public ReplayUiCoordinator(ExpertPvPClient app){
        this.app=Objects.requireNonNull(app);
        stored=new ReplayStoredUi(app,this);
        annotations=new ReviewAnnotationStore(Minecraft.getInstance().gameDirectory.toPath().resolve("expertpvp/combat-notes"),ExpertPvPClient.LOGGER::warn);
        subscription=app.duels().lifecycle().subscribe(this::boundary);
    }
    private void boundary(LifecycleEvent event){
        if(event.matchId()==null)return;
        switch(event.kind()){
            case ACCEPTED,MATCH_START,MANUAL_START->{
                if(!event.matchId().equals(openingId)){openingId=event.matchId();openingStamp=event.stamp();}
                pendingAuto=null;
                cancelTransfers();
                ReplayPlayerScreen.closeActiveForMatch();
                stored.closeForMatch();
                if(review!=null){var previous=review;previous.dismiss();var mc=Minecraft.getInstance();if(mc.screen==previous)mc.setScreen(null);review=null;}
            }
            case MATCH_END,MANUAL_END,CANCEL,DISCONNECT->{
                TimelineStamp start=event.matchId().equals(openingId)?openingStamp:event.stamp();
                String profile=event.profile()==null?null:event.profile().id();
                var effective=app.moduleSettings().effective(profile);
                boolean consumerEnabled=effective.analyticsEnabled()||effective.recordingEnabled();
                boolean hasExistingData=app.matchModules()!=null&&app.matchModules().manifest(event.matchId()).isPresent();
                if(consumerEnabled||hasExistingData){
                    boolean autoOpen=effective.autoOpenReview()&&(!"pvplegacy".equals(profile)||event.kind()==LifecycleEvent.Kind.MANUAL_END||event.reason()==LifecycleEvent.EndReason.OBSERVED);
                    closedMatches.put(event.matchId(),new ClosedMatch(event.matchId(),start,event.stamp(),profile,autoOpen));
                    while(closedMatches.size()>20)closedMatches.remove(closedMatches.keySet().iterator().next());
                    if(consumerEnabled&&autoOpen)pendingAuto=event.matchId();
                }
                openingId=null;openingStamp=null;
            }
            default->{ }
        }
    }
    public String status(){return stored.status().isBlank()?status:stored.status();}
    public void refreshLibrary(){stored.refresh(null);}
    public void nextLibraryPage(){stored.nextPage();}
    public void previousLibraryPage(){stored.previousPage();}
    public boolean hasMoreLibraryPages(){return stored.hasMore();}
    public void openExport(Screen parent,UUID viewId){app.openReplayExport(parent,viewId);}
    public ReviewAnnotationStore annotations(){return annotations;}
    public Optional<CombatReviewScreen> currentReview(){return Optional.ofNullable(review);}
    public List<Entry> entries(){
        var result=new ArrayList<Entry>();var modules=app.matchModules();var summary=modules.lastSummary().orElse(null);
        var ids=new LinkedHashSet<UUID>(closedMatches.keySet());if(summary!=null)ids.add(summary.matchId());
        for(var manifest:modules.manifests())ids.add(manifest.viewId());
        for(UUID id:ids){
            if(app.duels().lifecycle().snapshot().active()&&id.equals(app.duels().lifecycle().snapshot().matchId()))continue;
            var manifest=modules.manifest(id).orElse(null);boolean hasStats=summary!=null&&summary.matchId().equals(id);
            boolean hasRecording=manifest!=null&&!manifest.segments().isEmpty();if(!hasStats&&!hasRecording)continue;
            result.add(new Entry(id,hasStats,hasRecording,hasStats&&summary.partial()||manifest!=null&&manifest.partial(),hasStats?summary.rounds().size():manifest.rounds().size()));
        }
        Collections.reverse(result);var combined=new LinkedHashMap<UUID,Entry>();for(var entry:result)combined.put(entry.matchId(),entry);
        for(var entry:stored.entries()){var old=combined.get(entry.matchId());combined.put(entry.matchId(),old==null?entry:new Entry(old.matchId(),old.analytics()||entry.analytics(),stored.knows(entry.matchId())?entry.recording():old.recording()||entry.recording(),old.partial()||entry.partial(),stored.knows(entry.matchId())?entry.rounds():Math.max(old.rounds(),entry.rounds()),entry.saved(),entry.imported()));}
        return List.copyOf(combined.values());
    }
    public void tick(){
        if(closed)return;stored.tick();var mc=Minecraft.getInstance();
        if(!storageStartupChecked){
            storageStartupChecked=true;var preferences=app.moduleSettings().get();
            if(preferences.recordingEnabled||preferences.servers.values().stream().anyMatch(value->Boolean.TRUE.equals(value.recordingEnabled)))stored.refresh(null);
        }
        boolean test=System.getProperty("fabric.client.gametest")!=null;
        if(!offered&&(!test||Boolean.getBoolean("expertpvp.replayP4Startup"))&&mc.screen instanceof TitleScreen&&mc.level==null&&mc.getOverlay()==null){
            offered=true;
            if(FirstRunCoordinator.shouldOffer(app.appearance().get(),app.legacyConfigExisted(),true))app.openFirstRun(mc.screen,false);
        }
        if(pendingAuto==null||app.duels().lifecycle().snapshot().active()||mc.player==null||!mc.player.isAlive()||mc.screen!=null)return;
        UUID id=pendingAuto;
        var closedMatch=closedMatches.get(id);var preferences=app.moduleSettings().effective(closedMatch==null?null:closedMatch.profileId());
        if(!preferences.autoOpenReview()||!preferences.analyticsEnabled()&&!preferences.recordingEnabled()){pendingAuto=null;return;}
        var pending=app.matchModules().diagnostics();if(pending.summariesPending()!=0||pending.segmentsPending()!=0||app.matchModules().recording().busy())return;
        if(data(id).isPresent()){pendingAuto=null;openReview(null,id);}
        else pendingAuto=null;
    }
    public Optional<ReviewData> data(UUID id){
        var pending=app.matchModules().diagnostics();if(pending.summariesPending()!=0||pending.segmentsPending()!=0||app.matchModules().recording().busy())return Optional.empty();
        var summary=app.matchModules().lastSummary().filter(value->value.matchId().equals(id)).orElse(null);
        var manifest=app.matchModules().manifest(id).orElse(null);
        if(summary==null&&(manifest==null||manifest.segments().isEmpty()))return Optional.empty();
        if(app.duels().lifecycle().snapshot().active()&&id.equals(app.duels().lifecycle().snapshot().matchId()))return Optional.empty();
        var closed=closedMatches.get(id);
        TimelineStamp start=summary!=null?summary.start():closed==null?null:closed.start();
        TimelineStamp end=summary!=null?summary.end():closed==null?null:closed.end();
        if(start==null||end==null)return Optional.empty();
        return Optional.of(new ReviewData(id,start,end,summary,manifest,app.matchModules().navigationMoments(id),true,null));
    }
    public boolean openReview(Screen parent,UUID id){
        if(app.duels().lifecycle().snapshot().active()){status=UiText.tr("expertpvp.ui.review_available_after_the_match_ends_b2b9a825");return false;}
        if(review!=null){var old=review;old.dismiss();if(parent==old)parent=null;}
        var data=data(id);
        if(stored.knows(id)||data.isPresent()&&data.get().recordingAvailable()){stored.openReview(parent,id,data.orElse(null));status="";return true;}
        if(data.isEmpty()&&stored.knowsStatistics(id)){stored.openStatistics(parent,id);status="";return true;}
        if(data.isEmpty()){status=UiText.tr("expertpvp.ui.match_data_is_still_saving_or_unavailable_363d7ade");return false;}
        displayStoredReview(parent,data.get(),annotations,null,()->{});return true;
    }
    void displayStoredReview(Screen parent,ReviewData data,ReviewAnnotationStore notes,CombatReviewScreen.StorageActions storage,Runnable released){
        review=new CombatReviewScreen(parent,app,data,new CombatReviewScreen.Actions(){
            public void openReplay(UUID source,KeyMoment moment){ReplayUiCoordinator.this.openReplay(Minecraft.getInstance().screen,source,moment);}
            public void applyAppearance(AppearanceState state){app.applyAppearance(state);}
            public long clientTickSeq(){return app.matchModules().currentClientTickSeq();}
            public ReviewAnnotationStore annotations(){return notes;}
            public CombatReviewScreen.StorageActions storage(){return storage;}
            public boolean autoOpen(){return app.moduleSettings().get().autoOpenReview;}
            public void autoOpen(boolean enabled){var settings=app.moduleSettings().get();settings.autoOpenReview=enabled;app.applyModuleSettings(settings);}
            public void closed(UUID source){review=null;released.run();}
        });
        Minecraft.getInstance().setScreen(review);status="";
    }
    void updateStoredManifest(MatchManifest manifest){if(review!=null&&!review.closed())review.recordingAvailability(manifest);}
    public boolean openReplay(Screen parent,UUID source,KeyMoment moment){
        if(app.duels().lifecycle().snapshot().active()){status=UiText.tr("expertpvp.ui.wait_for_the_match_to_end_c41f0031");return false;}
        var manifest=stored.activeManifest(source);if(manifest==null)manifest=app.matchModules().manifest(source).orElse(null);
        if(manifest==null){status=UiText.tr("expertpvp.ui.no_recording_for_this_match_34a0b7a6");return false;}
        long time=moment==null?-1:moment.stamp().timeUs();
        var candidates=manifest.segments().stream().filter(segment->segment.sourceMatchId().equals(source)).sorted(Comparator.comparingLong(MatchManifest.SegmentRef::startUs)).toList();
        var navigation=moment==null?null:KeyMomentNavigation.resolve(source,moment,manifest);
        var segment=moment==null?candidates.stream().findFirst().orElse(null):navigation.canSeek()?candidates.stream().filter(value->value.recordingId().equals(navigation.recordingId())).findFirst().orElse(null):null;
        if(segment==null){status=UiText.tr("expertpvp.ui.no_recording_at_the_selected_position_9dbc8afd");return false;}
        Stamp selected=moment==null?null:new Stamp(navigation.timeUs(),navigation.eventSeq()==null?Long.MAX_VALUE:navigation.eventSeq(),navigation.eventSeq()==null?Long.MAX_VALUE:moment.stamp().clientTickSeq());
        stored.openPlayer(parent,segment.recordingId(),selected);status="";return true;
    }
    @Override public void close(){
        if(closed)return;closed=true;cancelTransfers();ReplayPlayerScreen.closeActiveForMatch();if(review!=null)review.dismiss();stored.close();annotations.close();
        try{subscription.close();}catch(Exception failure){ExpertPvPClient.LOGGER.warn("Review subscription close: {}",failure.toString());}
        review=null;closedMatches.clear();pendingAuto=null;
    }
}
