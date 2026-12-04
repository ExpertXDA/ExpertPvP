package dev.expertpvp.modules;

import dev.expertpvp.analytics.*;
import dev.expertpvp.analytics.AnalyticsModel.*;
import dev.expertpvp.duel.lifecycle.*;
import dev.expertpvp.replay.capture.*;
import dev.expertpvp.replay.model.EprjModel;
import dev.expertpvp.replay.storage.ByteBudget;
import dev.expertpvp.timeline.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import java.nio.charset.StandardCharsets;

/** Client-owned composition. Either consumer can stop without resetting the logical match or its clock. */
public final class MatchModuleCoordinator implements AutoCloseable {
    public interface Environment {
        UUID selfId();
        boolean captureAvailable();
        EpochSpec epoch(EprjModel.Reason reason,Long roundId);
        EprjModel.Meta metadata(UUID matchId);
    }
    public interface Observer extends AutoCloseable {
        void start(); void tick(); void requestOwnSnapshot();
        default boolean active(){return true;}
        long ownHealthReads();
        @Override void close();
    }
    @FunctionalInterface public interface ObserverFactory {Observer create(Consumer<RawObservation> consumer);}
    public record Diagnostics(UUID matchId,boolean analytics,boolean recording,boolean observer,
                              long collectorsCreated,long observations,long metricRuns,long nativeHealthReads,
                              int summariesPending,int segmentsPending,long managedBytes,long managedPeakBytes,String lastError){}
    private static final int ROTATE_BOUNDARIES=96,MAX_PENDING=2;
    private final Thread owner=Thread.currentThread();
    private final MatchLifecycleService lifecycle;
    private final Environment environment;
    private final ObserverFactory observers;
    private final ReplayRecordingController recorder;
    private final MatchSummaryStore summaries;
    private final ByteBudget budget;
    private final RecordingStorage storage;
    private final Map<UUID,RecordingStorage.Permit> storagePermits=new HashMap<>();
    private final Map<CompletableFuture<ReplayRecordingController.ClosedSegment>,RecordingStorage.Permit> storageBindings=new IdentityHashMap<>();
    private final List<CompletableFuture<Void>> pendingStorage=new ArrayList<>();
    private record PendingAdmission(UUID matchId,UUID recordingId,long tick,CaptureSettings settings,
                                    List<EprjModel.TimedEvent> prelude,CompletableFuture<RecordingStorage.Permit> result) { }
    private PendingAdmission admission;
    private final Consumer<String> errors;
    private final AutoCloseable subscription;
    private final List<CompletableFuture<MatchSummaryStore.CompletedSummary>> pendingSummaries=new ArrayList<>();
    private final List<CompletableFuture<ReplayRecordingController.ClosedSegment>> pendingSegments=new ArrayList<>();
    private final Map<UUID,MatchManifest> manifests=new LinkedHashMap<>();
    private final Set<UUID> completedSegments=new LinkedHashSet<>();
    private final Map<UUID,NavigationLog> navigation=new LinkedHashMap<>();
    private static final class NavigationLog implements AutoCloseable {
        final ByteBudget.Account charge;final List<KeyMoment> moments=new ArrayList<>();
        NavigationLog(ByteBudget.Account charge){this.charge=charge;}
        public void close(){moments.clear();charge.close();}
    }
    private CompletableFuture<ReplayRecordingController.ClosedSegment> observedControllerCompletion;
    private ModuleSettings settings;
    private ModuleSettings.Effective effective=new ModuleSettings.Effective(false,false,true);
    private UUID matchId,self;
    private EventTimeline timeline;
    private TimelineStamp logicalStart;
    private Long roundId,roundStartUs;
    private LifecycleEvent.ProfileRef profile;
    private Set<UUID> participants=Set.of();
    private AnalyticsCollector analytics;
    private ByteBudget.Reservation analyticsCharge,lastSummaryCharge;
    private Observer observer;
    private MatchSummary lastSummary;
    private MatchSummaryStore.StoredSummary lastStoredSummary;
    private boolean closed,recordingRequested,recordingPartial,observerFailed;
    private long tick,collectorsCreated,observations,metricRuns,retiredHealthReads;
    private String lastError="";

    public MatchModuleCoordinator(MatchLifecycleService lifecycle,ModuleSettings settings,Environment environment,
                                  ObserverFactory observers,ReplayRecordingController recorder,MatchSummaryStore summaries,
                                  ByteBudget budget,Consumer<String> errors){
        this(lifecycle,settings,environment,observers,recorder,summaries,budget,errors,RecordingStorage.INTERNAL);
    }
    public MatchModuleCoordinator(MatchLifecycleService lifecycle,ModuleSettings settings,Environment environment,
                                  ObserverFactory observers,ReplayRecordingController recorder,MatchSummaryStore summaries,
                                  ByteBudget budget,Consumer<String> errors,RecordingStorage storage){
        this.lifecycle=Objects.requireNonNull(lifecycle);this.environment=Objects.requireNonNull(environment);
        this.observers=Objects.requireNonNull(observers);this.recorder=Objects.requireNonNull(recorder);
        this.summaries=Objects.requireNonNull(summaries);this.budget=Objects.requireNonNull(budget);this.errors=Objects.requireNonNull(errors);this.storage=Objects.requireNonNull(storage);
        settings.validate();this.settings=ModuleSettingsManager.copy(settings);subscription=lifecycle.subscribe(this::onLifecycle);
    }
    private void owner(){if(Thread.currentThread()!=owner)throw new IllegalStateException("Match modules outside client owner");}
    private void fail(String module,Exception failure){lastError=module+": "+failure;errors.accept(lastError);}
    public void applySettings(ModuleSettings next){
        owner();if(closed)throw new IllegalStateException("Match modules closed");next.validate();settings=ModuleSettingsManager.copy(next);
        effective=settings.effective(profile==null?null:profile.id());observerFailed=false;if(matchId==null)return;
        if(effective.analyticsEnabled()||effective.recordingEnabled())ensureManifest(true,"MODULE_ENABLED_DURING_MATCH");
        if(!effective.analyticsEnabled()&&analytics!=null&&analytics.diagnostics().enabled()){
            try{analytics.pause(nextStamp());}catch(RuntimeException failure){stopAnalytics(failure);}
        }else if(effective.analyticsEnabled()&&(analytics==null||!analytics.diagnostics().enabled()&&!analytics.diagnostics().overflowed()))startAnalytics(nextStamp());
        if(!effective.recordingEnabled()){
            recordingRequested=false;finishRecording(EprjModel.Reason.MODULE_DISABLED,true,"MODULE_DISABLED");
        }else if(!recordingRequested){recordingRequested=true;recordingPartial=true;startRecording(List.of());}
        if(recordingRequested)ensureNavigation();
        reconcileObserver();
    }
    public void beginTick(long sequence){
        owner();if(closed)return;if(sequence<tick)throw new IllegalArgumentException("Module tick rewind");tick=sequence;
        // Lifecycle deadlines can synchronously publish shared-stamp events. Admit this tick
        // in the producer first, otherwise it still validates against the preceding tick.
        if(recorder.active())try{recorder.beginTick(sequence);}catch(RuntimeException failure){fail("Recording tick",failure);finishRecording(EprjModel.Reason.UNSPECIFIED,true,"CLIENT_TICK_FAILED");}
        lifecycle.clientTick(sequence);
        poll();
        if(matchId!=null&&recordingRequested&&!recorder.busy()&&environment.captureAvailable())startRecording(List.of());
        if(recorder.active())try{recorder.beginTick(sequence);}catch(RuntimeException failure){fail("Recording tick",failure);finishRecording(EprjModel.Reason.UNSPECIFIED,true,"CLIENT_TICK_FAILED");}
        reconcileObserver();
    }
    public void endTick(){
        owner();if(closed)return;
        if(recorder.active())try{recorder.sample();}catch(RuntimeException failure){fail("Recording sample",failure);finishRecording(EprjModel.Reason.UNSPECIFIED,true,"CLIENT_SAMPLE_FAILED");}
        if(observer!=null)try{observer.tick();if(!observer.active())observerFailure(new IllegalStateException("Native observer stopped"));}catch(RuntimeException failure){observerFailure(failure);}
        if(recorder.active())try{recorder.endTick();}catch(RuntimeException failure){fail("Recording tick end",failure);finishRecording(EprjModel.Reason.UNSPECIFIED,true,"CLIENT_TICK_FAILED");}
        if(recorder.active()&&recorder.diagnostics().matchBoundaries()>=ROTATE_BOUNDARIES){
            finishRecording(EprjModel.Reason.ROUND_BOUNDARY,false,"SEGMENT_BOUNDARY_LIMIT");
        }
        poll();reconcileObserver();
    }
    private TimelineStamp nextStamp(){return timeline.next(tick);}
    private boolean analyticsActive(){return analytics!=null&&analytics.diagnostics().enabled();}
    private void startAnalytics(TimelineStamp stamp){
        try{
            if(analytics==null){
                if(self==null)throw new IllegalStateException("Own UUID unavailable");
                AnalyticsConfig config=AnalyticsConfig.defaults();
                // Charge space for the retained observation before admitting it to the match.
                analyticsCharge=budget.reserve(config.maxEvents()*192L);
                analytics=new AnalyticsCollector(matchId,self,logicalStart,config);collectorsCreated++;
            }
            analytics.resume(stamp,roundId,roundStartUs);
            if(observer!=null)try{observer.requestOwnSnapshot();}catch(RuntimeException failure){observerFailure(failure);}
        }catch(Exception failure){stopAnalytics(failure);}
    }
    private void stopAnalytics(Exception failure){
        fail("Analytics",failure);if(analytics!=null)analytics.discard();analytics=null;
        if(analyticsCharge!=null){analyticsCharge.close();analyticsCharge=null;}
    }
    private void reconcileObserver(){
        boolean needed=matchId!=null&&(analyticsActive()||recorder.active());
        if(!needed){closeObserver();return;}
        if(observer==null&&!observerFailed)try{observer=observers.create(this::observe);observer.start();}catch(RuntimeException failure){observerFailure(failure);}
    }
    private void closeObserver(){
        Observer closing=observer;observer=null;if(closing==null)return;
        try{retiredHealthReads+=closing.ownHealthReads();}catch(RuntimeException failure){fail("Observer diagnostics",failure);}
        try{closing.close();}catch(RuntimeException failure){fail("Observer retirement",failure);}
    }
    private void observerFailure(RuntimeException failure){
        fail("Combat observer",failure);observerFailed=true;closeObserver();recordingPartial=true;
        if(matchId==null)return;
        observe(new RawObservation(new CoverageGap("COMBAT_OBSERVER_FAILED"),Quality.PARTIAL,Provenance.DERIVED,"observer.failure"));
        if(analyticsActive())try{analytics.pause(nextStamp());}catch(RuntimeException secondary){stopAnalytics(secondary);}
    }
    public void observe(RawObservation raw){
        owner();if(closed||matchId==null||!analyticsActive()&&!recorder.active())return;
        ObservedEvent event=raw.stamp(nextStamp(),roundId);observations++;
        if(analyticsActive())try{analytics.accept(event);}catch(RuntimeException failure){stopAnalytics(failure);}
        if(recorder.active())try{
            ReplayObservationTranslator.observation(event,self,id->recorder.capturedTrack(id).orElse(null),recorder.contextEpochId())
                .ifPresent(wire->recorder.emitStamped(event.stamp(),wire));
        }catch(RuntimeException failure){fail("Recording observation",failure);finishRecording(EprjModel.Reason.UNSPECIFIED,true,"OBSERVATION_FAILED");}
    }
    public void onLifecycle(LifecycleEvent event){
        owner();if(closed||event.matchId()==null)return;
        try{
            boolean opening=!event.matchId().equals(matchId);
            if(opening){
                if(event.kind()!=LifecycleEvent.Kind.ACCEPTED&&event.kind()!=LifecycleEvent.Kind.MANUAL_START&&event.kind()!=LifecycleEvent.Kind.MATCH_START)return;
                if(matchId!=null)finishMatch(nextStamp(),Outcome.UNKNOWN,"SUPERSEDED");
                matchId=event.matchId();timeline=lifecycle.timeline();logicalStart=event.stamp();profile=event.profile();self=environment.selfId();observerFailed=false;
                roundId=null;roundStartUs=null;participants=participantIds(event);effective=settings.effective(profile==null?null:profile.id());
                if(effective.analyticsEnabled()||effective.recordingEnabled())ensureManifest(event.partial(),event.reason().name());
                if(effective.analyticsEnabled())startAnalytics(event.stamp());
                recordingRequested=effective.recordingEnabled();recordingPartial=event.partial();
                if(recordingRequested)ensureNavigation();
                if(recordingRequested){
                    if(recorder.busy())recordingPartial=true;
                    startRecording(List.of(new EprjModel.TimedEvent(ReplayObservationTranslator.stamp(event.stamp()),ReplayObservationTranslator.boundary(event,null))));
                }
            }else{
                recordingPartial|=event.partial();
                participants=participantIds(event);
                if(recorder.active())try{
                    recorder.emitStamped(event.stamp(),ReplayObservationTranslator.boundary(event,recorder.contextEpochId()));recorder.setParticipants(participants);
                }catch(RuntimeException failure){fail("Recording boundary",failure);finishRecording(EprjModel.Reason.UNSPECIFIED,true,"BOUNDARY_FAILED");}
            }
            if(event.kind()==LifecycleEvent.Kind.ROUND_START){roundId=event.roundId();roundStartUs=event.stamp().timeUs();addRound(event);}
            BoundaryKind kind=boundary(event.kind());
            if(!opening&&kind!=null&&analyticsActive())try{analytics.accept(new ObservedEvent(event.stamp(),event.roundId(),new Boundary(kind,Outcome.valueOf(event.outcome().name()),event.reason().name()),
                event.partial()?Quality.PARTIAL:Quality.OBSERVED,event.evidence().source()==LifecycleEvent.Source.MANUAL?Provenance.MANUAL:Provenance.SERVER_PROFILE,event.evidence().ruleId()));}catch(RuntimeException failure){stopAnalytics(failure);}
            if(event.kind()==LifecycleEvent.Kind.ROUND_END){endRound(event);roundId=null;roundStartUs=null;}
            appendNavigation(event);
            if(terminal(event.kind()))finishMatch(event.stamp(),Outcome.valueOf(event.outcome().name()),event.reason().name());
            else if(recorder.active()&&recorder.diagnostics().matchBoundaries()>=ROTATE_BOUNDARIES)finishRecording(EprjModel.Reason.ROUND_BOUNDARY,false,"SEGMENT_BOUNDARY_LIMIT");
            reconcileObserver();
            if(event.kind()==LifecycleEvent.Kind.ROUND_START&&observer!=null)try{observer.requestOwnSnapshot();}catch(RuntimeException failure){observerFailure(failure);}
        }catch(RuntimeException failure){fail("Match lifecycle routing",failure);closeObserver();finishRecording(EprjModel.Reason.UNSPECIFIED,true,"ROUTING_FAILED");if(analytics!=null)stopAnalytics(failure);}
    }
    private static Set<UUID> participantIds(LifecycleEvent event){Set<UUID> ids=new LinkedHashSet<>();for(var participant:event.participants())ids.add(participant.uuid());return Set.copyOf(ids);}
    private static BoundaryKind boundary(LifecycleEvent.Kind kind){return switch(kind){
        case MATCH_START,MANUAL_START->BoundaryKind.MATCH_START;case ROUND_START->BoundaryKind.ROUND_START;case ROUND_END->BoundaryKind.ROUND_END;
        case MATCH_END,MANUAL_END->BoundaryKind.MATCH_END;case CANCEL->BoundaryKind.CANCEL;case DISCONNECT->BoundaryKind.DISCONNECT;
        case LEVEL_CHANGE->BoundaryKind.LEVEL_CHANGE;case UNKNOWN->BoundaryKind.UNKNOWN;case CONFLICT->BoundaryKind.CONFLICT;default->null;
    };}
    private static boolean terminal(LifecycleEvent.Kind kind){return switch(kind){case MATCH_END,MANUAL_END,CANCEL,DISCONNECT->true;default->false;};}
    private void startRecording(List<EprjModel.TimedEvent> prelude){
        if(!recordingRequested||matchId==null||recorder.busy()||!environment.captureAvailable())return;
        if(pendingSegments.size()+pendingStorage.size()>=MAX_PENDING){recordingPartial=true;lastError="Recording backpressure: previous segment still sealing";return;}
        try{
            if(admission==null){
                CaptureSettings defaults=CaptureSettings.DEFAULT;
                CaptureSettings capture=new CaptureSettings(settings.cellsPerTick,defaults.eventChangesPerTick(),defaults.cooperativeNanos(),defaults.budgetCheckCells(),defaults.residentSections(),settings.entityTracks,
                    Math.min(defaults.participantReserve(),settings.entityTracks),defaults.queueBytes(),defaults.checkpointIntervalUs(),defaults.storageLimits().withMaxFileBytes(settings.matchQuotaBytes));
                UUID recording=UUID.randomUUID();
                admission=new PendingAdmission(matchId,recording,tick,capture,List.copyOf(prelude),storage.admit(new RecordingStorage.Request(recording,matchId,settings.matchQuotaBytes)));
            }
            if(!admission.result().isDone())return;
            PendingAdmission accepted=admission;admission=null;RecordingStorage.Permit permit=accepted.result().join();
            if(!permit.recordingId().equals(accepted.recordingId())){permit.unused();throw new IllegalStateException("Storage admission identity mismatch");}
            if(!recordingRequested||!accepted.matchId().equals(matchId)){permit.unused();return;}
            long segmentQuota=Math.min(accepted.settings().storageLimits().maxFileBytes(),permit.quotaBytes());
            if(segmentQuota<64){permit.unused();throw new IllegalStateException("Storage admitted an invalid segment quota");}
            CaptureSettings capture=accepted.settings().withMaxFileBytes(segmentQuota);
            if(accepted.prelude().isEmpty()||accepted.tick()!=tick)recordingPartial=true;
            storagePermits.put(accepted.recordingId(),permit);
            try{
                var context=new ReplayRecordingController.Context(matchId,accepted.recordingId(),environment.metadata(matchId),environment.epoch(accepted.prelude().isEmpty()?EprjModel.Reason.MODULE_DISABLED:EprjModel.Reason.MATCH_START,roundId),recordingPartial,recordingPartial?"LATE_OR_RESUMED_CAPTURE":"");
                if(recorder.start(context,timeline,capture,tick,accepted.prelude(),participants)&&observer!=null)observer.requestOwnSnapshot();
                storageBindings.put(recorder.completion(),permit);
            }catch(RuntimeException failedStart){
                if(!recorder.busy()){storagePermits.remove(accepted.recordingId());permit.unused();}
                else storageBindings.put(recorder.completion(),permit);
                throw failedStart;
            }
        }catch(RuntimeException failure){cancelAdmission();recordingPartial=true;recordingRequested=false;fail("Recording storage/start",failure);}
    }
    private void cancelAdmission(){
        PendingAdmission pending=admission;admission=null;
        if(pending!=null)pending.result().thenAccept(RecordingStorage.Permit::unused);
    }
    private void finishRecording(EprjModel.Reason reason,boolean partial,String detail){
        cancelAdmission();
        if(!recorder.busy())return;
        recordingPartial|=partial;
        var future=recorder.finish(reason,timeline==null?0:timeline.timeUs(),timeline==null?0:timeline.lastAllocatedEventSeq(),recordingPartial,detail);
        if(!pendingSegments.contains(future)){if(pendingSegments.size()>=MAX_PENDING)throw new IllegalStateException("Segment completion cap");pendingSegments.add(future);}
    }
    private void finishMatch(TimelineStamp end,Outcome result,String reason){
        recordingRequested=false;finishRecording(reason.equals("INTERRUPTED")?EprjModel.Reason.DISCONNECT:EprjModel.Reason.UNSPECIFIED,!reason.equals("OBSERVED")&&!reason.equals("MANUAL"),reason);
        closeObserver();
        if(analytics!=null){
            ByteBudget.Reservation charge=analyticsCharge;analyticsCharge=null;
            try{
                Archive archive=analytics.seal(end,result,reason);analytics=null;
                if(pendingSummaries.size()>=MAX_PENDING)throw new RejectedExecutionException("Summary reduction backpressure");
                var future=summaries.persistArchive(archive);metricRuns++;
                // The retained archive stays charged until the next summary replaces it, or persistence fails.
                summaryCharges.put(future,charge);pendingSummaries.add(future);
            }catch(RuntimeException failure){if(charge!=null)charge.close();analytics=null;fail("Summary",failure);}
        }
        if(matchId!=null)storage.matchEnded(matchId);
        matchId=null;timeline=null;logicalStart=null;roundId=null;roundStartUs=null;participants=Set.of();
    }
    private final Map<CompletableFuture<MatchSummaryStore.CompletedSummary>,ByteBudget.Reservation> summaryCharges=new IdentityHashMap<>();
    public void poll(){
        owner();recorder.poll();
        for(var iterator=pendingStorage.iterator();iterator.hasNext();){var future=iterator.next();if(!future.isDone())continue;iterator.remove();try{future.join();}catch(RuntimeException failure){fail("Replay catalog publication",failure);}}
        if(recorder.status()==CaptureStatus.OFF&&pendingSummaries.isEmpty()&&pendingSegments.isEmpty())return;
        var automatic=recorder.completion();
        if(automatic!=observedControllerCompletion&&automatic.isDone()){
            observedControllerCompletion=automatic;if(!pendingSegments.contains(automatic))pendingSegments.add(automatic);
        }
        for(var iterator=pendingSegments.iterator();iterator.hasNext();){var future=iterator.next();if(!future.isDone())continue;iterator.remove();RecordingStorage.Permit storagePermit=storageBindings.remove(future);try{
            var segment=future.join();if(segment==null||!completedSegments.add(segment.context().recordingId()))continue;
            storagePermits.remove(segment.context().recordingId());
            try{appendSegment(segment);}
            finally{if(storagePermit!=null){
                pendingStorage.add(storagePermit.publish(segment,manifests.get(segment.context().logicalMatchId())));
                storagePermit=null;
            }}
            if(segment.captureResult().status()!=CaptureStatus.READY&&Objects.equals(matchId,segment.context().logicalMatchId())){recordingRequested=false;recordingPartial=true;}
            while(completedSegments.size()>MatchManifest.MAX_SEGMENTS)completedSegments.remove(completedSegments.iterator().next());
        }catch(RuntimeException failure){if(storagePermit!=null){storagePermits.remove(storagePermit.recordingId());storagePermit.failedCompletion();}recordingRequested=false;fail("Recording completion",failure);}}
        for(var iterator=pendingSummaries.iterator();iterator.hasNext();){var future=iterator.next();if(!future.isDone())continue;iterator.remove();var charge=summaryCharges.remove(future);
            try{var completed=future.join();if(lastSummaryCharge!=null)lastSummaryCharge.close();lastSummaryCharge=charge;lastSummary=completed.summary();lastStoredSummary=completed.stored();}
            catch(RuntimeException failure){if(charge!=null)charge.close();fail("Summary persistence",failure);}}
    }
    private void ensureManifest(boolean partial,String reason){
        if(manifests.containsKey(matchId))return;
        List<MatchManifest.RoundRef> rounds=roundId==null?List.of():List.of(new MatchManifest.RoundRef(matchId,roundId,roundStartUs,null,"UNKNOWN",profile==null?"manual":profile.id(),profile==null?1:profile.version()));
        manifests.put(matchId,new MatchManifest(matchId,1,"RECORDED",rounds,List.of(),partial,reason));trimManifests();
    }
    private void ensureNavigation(){
        if(navigation.containsKey(matchId))return;navigation.put(matchId,new NavigationLog(budget.account()));
        while(navigation.size()>2){UUID oldest=navigation.keySet().iterator().next();navigation.remove(oldest).close();}
    }
    private void appendNavigation(LifecycleEvent event){
        NavigationLog log=navigation.get(event.matchId());if(log==null)return;
        MomentKind kind=switch(event.kind()){case ROUND_START->MomentKind.ROUND_START;case ROUND_END->MomentKind.ROUND_END;case MATCH_END,MANUAL_END,CANCEL,DISCONNECT->MomentKind.MATCH_END;default->null;};
        if(kind==null)return;
        try{
            if(log.moments.size()>=8192)throw new IllegalStateException("Navigation marker cap8192");log.charge.grow(384);
            UUID id=UUID.nameUUIDFromBytes((event.matchId()+":navigation:"+event.stamp().eventSeq()).getBytes(StandardCharsets.UTF_8));
            String note=switch(kind){case ROUND_START->"Начало раунда";case ROUND_END->"Конец раунда";default->"Конец матча";};
            log.moments.add(new KeyMoment(id,event.stamp(),event.roundId(),kind,event.partial()?Quality.PARTIAL:Quality.OBSERVED,
                Set.of(event.evidence().source()==LifecycleEvent.Source.MANUAL?Provenance.MANUAL:Provenance.SERVER_PROFILE),null,event.stamp().eventSeq(),Map.of(),note));
        }catch(Exception failure){recordingPartial=true;fail("Navigation coverage",failure);}
    }
    private void addRound(LifecycleEvent event){
        MatchManifest manifest=manifests.get(event.matchId());if(manifest==null||event.roundId()==null)return;
        var round=new MatchManifest.RoundRef(event.matchId(),event.roundId(),event.stamp().timeUs(),null,"UNKNOWN",profile==null?"manual":profile.id(),profile==null?1:profile.version());
        manifests.put(event.matchId(),manifest.appendRecordedRound(round,event.partial()));
    }
    private void endRound(LifecycleEvent event){
        MatchManifest manifest=manifests.get(event.matchId());if(manifest==null||event.roundId()==null)return;
        manifests.put(event.matchId(),manifest.finishRecordedRound(event.roundId(),event.stamp().timeUs(),event.outcome().name(),event.partial()));
    }
    private void appendSegment(ReplayRecordingController.ClosedSegment segment){
        MatchManifest manifest=manifests.get(segment.context().logicalMatchId());if(manifest==null)return;
        manifests.put(manifest.viewId(),withSegment(manifest,segment));
    }
    private static MatchManifest withSegment(MatchManifest manifest,ReplayRecordingController.ClosedSegment segment){
        if(manifest==null)return null;
        boolean partial=segment.logicalPartial()||segment.captureResult().status()!=CaptureStatus.READY;
        if(segment.captureResult().journal()==null)return manifest.revise(true,segment.reason());
        var ref=new MatchManifest.SegmentRef(segment.context().recordingId(),segment.context().logicalMatchId(),segment.context().recordingId()+".eprj",segment.startUs(),segment.endUs(),segment.firstSeq(),segment.lastSeq(),partial,segment.reason());
        return manifest.appendSegment(ref,partial);
    }
    private void trimManifests(){while(manifests.size()>20){UUID first=manifests.keySet().iterator().next();if(first.equals(matchId))break;manifests.remove(first);}}
    public Optional<MatchSummary> lastSummary(){owner();return Optional.ofNullable(lastSummary);}
    public Optional<MatchSummaryStore.StoredSummary> lastStoredSummary(){owner();return Optional.ofNullable(lastStoredSummary);}
    public Optional<MatchManifest> manifest(UUID id){owner();return Optional.ofNullable(manifests.get(id));}
    public List<KeyMoment> navigationMoments(UUID id){owner();NavigationLog log=navigation.get(id);return log==null?List.of():List.copyOf(log.moments);}
    public long currentClientTickSeq(){owner();return tick;}
    public ReplayRecordingController recording(){return recorder;}
    public ByteBudget managedBudget(){owner();return budget;}
    public MatchSummaryStore summaryStore(){owner();return summaries;}
    public List<MatchManifest> manifests(){owner();return List.copyOf(manifests.values());}
    public Diagnostics diagnostics(){owner();return new Diagnostics(matchId,analyticsActive(),recorder.active(),observer!=null,collectorsCreated,observations,metricRuns,retiredHealthReads+(observer==null?0:observer.ownHealthReads()),pendingSummaries.size(),pendingSegments.size()+pendingStorage.size()+(admission==null?0:1),budget.used(),budget.peak(),lastError);}
    @Override public void close(){
        owner();if(closed)return;if(matchId!=null)finishMatch(nextStamp(),Outcome.UNKNOWN,"INTERRUPTED");closed=true;closeObserver();
        cancelAdmission();
        for(var binding:storageBindings.entrySet()){
            RecordingStorage.Permit permit=binding.getValue();
            var retainedManifests=Map.copyOf(manifests);
            binding.getKey().whenComplete((segment,failure)->{
                if(failure!=null||segment==null){permit.failedCompletion();return;}
                try{permit.publish(segment,withSegment(retainedManifests.get(segment.context().logicalMatchId()),segment));}
                catch(RuntimeException invalid){permit.failedCompletion();}
            });
        }
        storageBindings.clear();storagePermits.clear();
        try{subscription.close();}catch(Exception failure){fail("Lifecycle unsubscribe",failure);}recorder.close();summaries.close();
        if(lastSummaryCharge!=null){lastSummaryCharge.close();lastSummaryCharge=null;}lastSummary=null;
        for(var log:navigation.values())log.close();navigation.clear();
        for(var entry:summaryCharges.entrySet()){var charge=entry.getValue();entry.getKey().whenComplete((result,failure)->{if(charge!=null)charge.close();});}summaryCharges.clear();pendingSummaries.clear();
    }
}
