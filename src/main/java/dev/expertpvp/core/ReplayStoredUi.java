package dev.expertpvp.core;

import dev.expertpvp.i18n.UiText;
import dev.expertpvp.modules.*;
import dev.expertpvp.replay.model.EprjModel.Stamp;
import dev.expertpvp.replay.storage.ByteBudget;
import dev.expertpvp.replay.storage.library.*;
import dev.expertpvp.review.*;
import dev.expertpvp.screens.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.nio.file.*;
import static dev.expertpvp.replay.storage.library.StorageModel.*;

/** Client-owned asynchronous menu bridge. All disk work remains on storage/reader workers. */
final class ReplayStoredUi implements AutoCloseable {
    private record Opening(ReplayStorageService.ViewSnapshot snapshot,ReplayStorageService.ReviewPermit permit,
                           StoredSummaryProjectionReader.ProjectedSummary summary,String problem) implements AutoCloseable {
        public void close(){snapshot.close();if(summary!=null)summary.close();permit.close();}
    }
    private record Updated(Result result,ReplayStorageService.ViewSnapshot snapshot) implements AutoCloseable {public void close(){snapshot.close();}}
    private final ExpertPvPClient app;private final ReplayUiCoordinator coordinator;
    private CompletableFuture<ReplayStorageService.PageSnapshot> listing;
    private CompletableFuture<MatchSummaryStore.SummaryPage> statisticsListing;
    private MatchSummaryStore.SummaryPage statisticsPage;
    private CompletableFuture<StoredSummaryProjectionReader.ProjectedSummary> statisticsOpening;
    private StoredSummaryProjectionReader.ProjectedSummary statisticsOwner;
    private CompletableFuture<Opening> opening;
    private CompletableFuture<ReplayStorageService.ReadPermit> player;
    private Map<UUID,ViewSummary> listed=Map.of();private ByteBudget.Reservation listCharge,openingCharge;
    private Screen operation,parent;private ReviewData openingData;private Stamp selected;private Owned active;
    private boolean closed,more;private UUID after;private String status="";
    private UUID pageStart,statisticsAfter,statisticsStart;private boolean statisticsMore,refreshDeferred;
    private record Cursor(UUID value,UUID statistics){}private final Deque<Cursor> previous=new ArrayDeque<>();
    private AtomicBoolean openingCancelled;
    private AtomicBoolean statisticsScanCancelled;
    ReplayStoredUi(ExpertPvPClient app,ReplayUiCoordinator coordinator){this.app=app;this.coordinator=coordinator;}
    String status(){return status;}
    boolean knows(UUID id){return listed.containsKey(id);}
    boolean knowsStatistics(UUID id){return statisticsPage!=null&&statisticsPage.entries().stream().anyMatch(entry->entry.matchId().equals(id));}
    List<ReplayUiCoordinator.Entry> entries(){
        var values=new LinkedHashMap<UUID,ReplayUiCoordinator.Entry>();for(var view:listed.values())values.put(view.id(),new ReplayUiCoordinator.Entry(view.id(),false,!view.deleteRequested()&&view.recordings()>0,view.partial(),view.rounds(),view.saved(),view.imported()));
        if(statisticsPage!=null)for(var summary:statisticsPage.entries()){var old=values.get(summary.matchId());values.put(summary.matchId(),new ReplayUiCoordinator.Entry(summary.matchId(),true,old!=null&&old.recording(),summary.partial()||old!=null&&old.partial(),summary.rounds(),old!=null&&old.saved(),old!=null&&old.imported()));}
        return List.copyOf(values.values());
    }
    void refresh(UUID cursor){previous.clear();refresh(cursor,null);}
    private void refresh(UUID cursor,UUID statisticsCursor){
        if(closed||listing!=null||statisticsListing!=null)return;
        if(app.duels().lifecycle().snapshot().active()){refreshDeferred=true;status=UiText.tr("expertpvp.ui.library_will_refresh_after_the_match_ends_ea77524a");return;}
        pageStart=cursor;statisticsStart=statisticsCursor;refreshDeferred=false;
        var policy=ReplayRetention.Policy.from(app.moduleSettings().get());
        listing=app.replayStorage().discover().thenCompose(ignored->app.replayStorage().cleanup(policy))
            .thenCompose(ignored->app.replayStorage().listPage(cursor));status=UiText.tr("expertpvp.ui.reading_local_library_1e752065");
        statisticsScanCancelled=new AtomicBoolean();var cancellation=statisticsScanCancelled;
        statisticsListing=app.matchModules().summaryStore().discoverPage(statisticsCursor,app.replayBudget(),cancellation::get);
    }
    boolean hasMore(){return more||statisticsMore;}
    UUID cursor(){return after;}
    void nextPage(){if(!hasMore()||listing!=null||statisticsListing!=null)return;if(previous.size()>=128)previous.removeFirst();previous.addLast(new Cursor(pageStart,statisticsStart));refresh(after,statisticsAfter);}
    void previousPage(){if(listing!=null||statisticsListing!=null)return;Cursor cursor=previous.pollLast();refresh(cursor==null?null:cursor.value(),cursor==null?null:cursor.statistics());}
    void openStatistics(Screen parent,UUID id){
        cancelPending(false);this.parent=parent;AtomicBoolean cancelled=new AtomicBoolean();openingCancelled=cancelled;
        statisticsOpening=app.matchModules().summaryStore().loadProjection(id,app.replayBudget(),cancelled::get);progress(UiText.tr("expertpvp.ui.opening_statistics_e5061277"),UiText.tr("expertpvp.ui.verifying_stored_summary_without_loading_the_full_ev_cef16abc"));
    }
    void openReview(Screen parent,UUID id,ReviewData data){
        cancelPending(false);this.parent=parent;
        try{
            if(data!=null&&data.summary()!=null){
                openingCharge=app.replayBudget().reserve(ReviewSummaryProjection.referenceEnvelope(data.summary()));
                openingData=new ReviewData(data.sourceMatchId(),data.logicalStart(),data.logicalEnd(),ReviewSummaryProjection.from(data.summary()),data.manifest(),data.navigationMoments(),true,data.kit(),data.imported());
            }else openingData=data;
        }catch(Exception failure){status=UiText.tr("expertpvp.ui.insufficient_memory_for_review_2390957f");return;}
        AtomicBoolean cancelled=new AtomicBoolean();openingCancelled=cancelled;
        Path expertRoot=Minecraft.getInstance().gameDirectory.toPath().resolve("expertpvp");boolean loadSummary=data==null;
        opening=app.replayStorage().discover().thenCompose(ignored->app.replayStorage().acquireReview(id)).thenCompose(permit->
            app.replayStorage().getView(id).handle((snapshot,failure)->{if(failure!=null){permit.close();throw new CompletionException(failure);}return new Opening(snapshot,permit,null,"");}))
            .thenCompose(opened->{
                var view=opened.snapshot().value();if(!loadSummary||view.sourceMatches().size()!=1)return CompletableFuture.completedFuture(opened);
                UUID source=view.sourceMatches().getFirst();Path directory=view.importNamespace()==null?expertRoot.resolve("combat"):expertRoot.resolve("imported-combat").resolve(view.importNamespace().toString());
                return app.replayStorage().executeBulk(context->{
                    try{return new Opening(opened.snapshot(),opened.permit(),new StoredSummaryProjectionReader(context.budget()).read(directory.resolve(source+".combat.json"),source,cancelled::get),"");}
                    catch(NoSuchFileException missing){return opened;}
                    catch(java.io.IOException invalid){return new Opening(opened.snapshot(),opened.permit(),null,UiText.tr("expertpvp.ui.statistics_could_not_be_read_original_file_preserved_a91b7675"));}
                }).whenComplete((result,failure)->{if(failure!=null)opened.close();});
            });
        progress(UiText.tr("expertpvp.ui.opening_recording_1f3c0ce8"),UiText.tr("expertpvp.ui.verifying_local_files_and_recording_access_e4c7d8a2"));
    }
    void openPlayer(Screen parent,UUID recordingId,Stamp stamp){
        if(closed||app.duels().lifecycle().snapshot().active()){status=UiText.tr("expertpvp.ui.wait_for_the_match_to_end_c41f0031");return;}
        cancelPending(false);this.parent=parent;selected=stamp;
        player=app.replayStorage().acquireRead(recordingId);progress(UiText.tr("expertpvp.ui.opening_3d_replay_24b5736f"),UiText.tr("expertpvp.ui.verifying_recording_server_connection_stays_active_114ae28c"));
    }
    private void progress(String title,String message){operation=new ReplayOperationScreen(app,title,message,()->cancelPending(true));Minecraft.getInstance().setScreen(operation);}
    private void cancelPending(boolean restore){
        if(openingCancelled!=null){openingCancelled.set(true);openingCancelled=null;}
        if(opening!=null){opening.thenAccept(Opening::close);opening=null;}
        if(statisticsOpening!=null){statisticsOpening.thenAccept(StoredSummaryProjectionReader.ProjectedSummary::close);statisticsOpening=null;}
        if(player!=null){player.thenAccept(ReplayStorageService.ReadPermit::close);player=null;}
        openingData=null;if(openingCharge!=null){openingCharge.close();openingCharge=null;}
        if(restore&&Minecraft.getInstance().screen==operation)Minecraft.getInstance().setScreen(parent instanceof CombatReviewScreen review&&review.closed()?null:parent);
        operation=null;
    }
    void tick(){
        if(closed)return;
        if(refreshDeferred&&!app.duels().lifecycle().snapshot().active())refresh(null);
        if(listing!=null&&listing.isDone()){
            var done=listing;listing=null;
            try(var page=done.join()){
                var charge=app.replayBudget().reserve(64L*512);var entries=new LinkedHashMap<UUID,ViewSummary>();page.value().entries().forEach(entry->entries.put(entry.id(),entry));
                if(listCharge!=null)listCharge.close();listCharge=charge;listed=Collections.unmodifiableMap(entries);more=page.value().hasMore();after=page.value().after();status="";
            }catch(Exception failure){status=UiText.tr("expertpvp.ui.could_not_read_library_f978661f")+message(failure);}
        }
        if(statisticsListing!=null&&statisticsListing.isDone()){
            var done=statisticsListing;statisticsListing=null;
            try{var page=done.join();if(statisticsPage!=null)statisticsPage.close();statisticsPage=page;statisticsMore=page.hasMore();statisticsAfter=page.after();if(page.invalidFiles()>0)status=UiText.tr("expertpvp.ui.some_summaries_could_not_be_read_original_files_pres_61e269d9");}
            catch(CompletionException failure){if(statisticsScanCancelled==null||!statisticsScanCancelled.get())status=UiText.tr("expertpvp.ui.could_not_read_summaries_c3fc7987")+message(failure);}
            statisticsScanCancelled=null;
        }
        if(statisticsOpening!=null&&statisticsOpening.isDone()){
            var done=statisticsOpening;statisticsOpening=null;
            try{var lease=done.join();if(app.duels().lifecycle().snapshot().active()||Minecraft.getInstance().screen!=operation){lease.close();return;}
                statisticsOwner=lease;var summary=lease.view();var data=new ReviewData(summary.matchId(),summary.start(),summary.end(),summary,null,List.of(),true,null);
                coordinator.displayStoredReview(parent,data,coordinator.annotations(),null,()->{lease.close();if(statisticsOwner==lease)statisticsOwner=null;});operation=null;status="";
            }catch(Exception failure){if(statisticsOwner!=null){statisticsOwner.close();statisticsOwner=null;}status=UiText.tr("expertpvp.ui.could_not_open_summary_09ad4283")+message(failure);if(Minecraft.getInstance().screen==operation)Minecraft.getInstance().setScreen(parent);operation=null;}
        }
        if(active!=null)active.poll();
        if(opening!=null&&opening.isDone()){
            var done=opening;opening=null;ReviewData data=openingData;openingData=null;var charge=openingCharge;openingCharge=null;
            boolean ownerInstalled=false;
            try{
                Opening result=done.join();
                if(app.duels().lifecycle().snapshot().active()||Minecraft.getInstance().screen!=operation){result.close();if(charge!=null)charge.close();return;}
                boolean imported=result.snapshot().value().importNamespace()!=null||data!=null&&data.imported();
                if(data!=null&&data.imported()!=imported)data=new ReviewData(data.sourceMatchId(),data.logicalStart(),data.logicalEnd(),data.summary(),data.manifest(),data.navigationMoments(),true,data.kit(),imported);
                if(active!=null)active.close(true);active=new Owned(result,charge,data==null?null:data.manifest());ownerInstalled=true;var owner=active;
                if(data==null&&result.summary()!=null){var summary=result.summary().view();data=new ReviewData(summary.matchId(),summary.start(),summary.end(),summary,owner.availableManifest(),List.of(),true,null,imported);}
                else if(data!=null)data=new ReviewData(data.sourceMatchId(),data.logicalStart(),data.logicalEnd(),data.summary(),owner.availableManifest(data.manifest()),data.navigationMoments(),true,data.kit(),imported);
                if(data!=null)coordinator.displayStoredReview(parent,data,owner.notes(),owner.actions(data.sourceMatchId()),()->owner.close(true));
                else Minecraft.getInstance().setScreen(new ReplayRecordScreen(parent,app,owner));
                operation=null;status="";
            }catch(Exception failure){
                if(ownerInstalled&&active!=null)active.close(false);if(charge!=null)charge.close();status=UiText.tr("expertpvp.ui.could_not_open_recording_7de89c51")+message(failure);
                boolean statisticsShown=false;
                if(data!=null&&data.summary()!=null&&!app.duels().lifecycle().snapshot().active()&&Minecraft.getInstance().screen==operation){
                    dev.expertpvp.replay.storage.ByteBudget.Reservation fallbackCharge=null;
                    try{
                        fallbackCharge=app.replayBudget().reserve(ReviewSummaryProjection.referenceEnvelope(data.summary()));var retained=fallbackCharge;
                        var stats=new ReviewData(data.sourceMatchId(),data.logicalStart(),data.logicalEnd(),data.summary(),null,data.navigationMoments(),true,data.kit(),data.imported());
                        coordinator.displayStoredReview(parent,stats,coordinator.annotations(),null,retained::close);statisticsShown=true;
                        status=UiText.tr("expertpvp.ui.3d_recording_unavailable_match_statistics_retained_d8da9c10");
                    }catch(Exception unavailable){if(fallbackCharge!=null)fallbackCharge.close();}
                }
                if(!statisticsShown&&Minecraft.getInstance().screen==operation)Minecraft.getInstance().setScreen(parent);operation=null;
            }
        }
        if(player!=null&&player.isDone()){
            var done=player;player=null;
            try{
                var permit=done.join();if(app.duels().lifecycle().snapshot().active()||Minecraft.getInstance().screen!=operation){permit.close();return;}
                Minecraft.getInstance().setScreen(new ReplayPlayerScreen(parent,app,permit,selected));operation=null;status="";
            }catch(Exception failure){status=UiText.tr("expertpvp.ui.could_not_open_replay_eb98b0f2")+message(failure);if(Minecraft.getInstance().screen==operation)Minecraft.getInstance().setScreen(parent);operation=null;}
        }
    }
    MatchManifest activeManifest(UUID source){if(active==null||active.closed)return null;var view=active.snapshot.value();return view.sourceMatches().contains(source)?active.availableManifest():null;}
    private static String message(Throwable error){while(error instanceof CompletionException&&error.getCause()!=null)error=error.getCause();return error.getMessage()==null?UiText.tr("expertpvp.ui.input_output_error_bad5b14a"):error.getMessage();}
    private final class Owned implements ReplayRecordScreen.Actions {
        private ReplayStorageService.ViewSnapshot snapshot;private final ReplayStorageService.ReviewPermit permit;private final ByteBudget.Reservation projection;
        private final StoredSummaryProjectionReader.ProjectedSummary storedSummary;
        private final MatchManifest initialManifest;
        private CompletableFuture<Updated> action;private StorageUiText.Action actionKind=StorageUiText.Action.UPDATE;private boolean closed,savePending,saveFailed,recoveryPending;private String notice="";private ReviewAnnotationStore importedNotes;
        Owned(Opening opening,ByteBudget.Reservation projection,MatchManifest initialManifest){snapshot=opening.snapshot();permit=opening.permit();this.projection=projection;storedSummary=opening.summary();notice=opening.problem();this.initialManifest=initialManifest;}
        MatchManifest availableManifest(){return availableManifest(view().grouping()==null?initialManifest:view().grouping());}
        MatchManifest availableManifest(MatchManifest original){
            if(original==null)return null;var available=new HashSet<UUID>();
            if(!view().deleteRequested())for(var record:recordings())if(record.journalBytes()>=64&&(record.publication()==Publication.READY||record.publication()==Publication.RECOVERED_PARTIAL))available.add(record.id());
            var segments=original.segments().stream().filter(segment->available.contains(segment.recordingId())).toList();
            return segments.size()==original.segments().size()?original:new MatchManifest(original.viewId(),original.revision(),original.operation(),original.rounds(),segments,true,"RECORDING_UNAVAILABLE_IN_VIEW");
        }
        ReviewAnnotationStore notes(){
            if(snapshot.value().importNamespace()==null)return coordinator.annotations();
            if(importedNotes==null)importedNotes=new ReviewAnnotationStore(Minecraft.getInstance().gameDirectory.toPath().resolve("expertpvp/imported-combat").resolve(snapshot.value().importNamespace().toString()),ExpertPvPClient.LOGGER::warn);
            return importedNotes;
        }
        public View view(){return snapshot.value();}public List<ReplayStorageService.RecordingInfo> recordings(){return snapshot.recordings();}
        public String status(){return notice;}public boolean busy(){return action!=null;}
        public void play(Screen parent,UUID recording){openPlayer(parent,recording,null);}
        public void save(){perform(()->app.replayStorage().save(view().id(),view().revision()),StorageUiText.Action.SAVE);}
        public void delete(){saveFailed=false;perform(()->app.replayStorage().delete(view().id(),view().revision()),StorageUiText.Action.DELETE);}
        public void recover(UUID recording,long revision){if(action!=null)return;recoveryPending=true;perform(()->app.replayStorage().recover(recording,revision),StorageUiText.Action.RECOVER);}
        private boolean notesPending(){var store=notes();for(UUID source:view().sourceMatches())if(ReviewAnnotationStore.writePending(store.file(source)))return true;return false;}
        public void export(Screen parent){if(notesPending()){notice=UiText.tr("expertpvp.ui.wait_for_notes_to_save_before_export_ca7879b0");return;}coordinator.openExport(parent,view().id());}
        private CompletableFuture<CombatReviewScreen.StorageResult> perform(java.util.function.Supplier<CompletableFuture<Result>> operation,StorageUiText.Action kind){
            if(closed||action!=null)return CompletableFuture.completedFuture(new CombatReviewScreen.StorageResult(false,UiText.tr("expertpvp.ui.previous_operation_is_still_running_dd232aa8")));
            UUID id=view().id();actionKind=kind;savePending=kind==StorageUiText.Action.SAVE;
            action=operation.get().thenCompose(result->app.replayStorage().getView(id).thenApply(snapshot->new Updated(result,snapshot)));
            return action.thenApply(updated->new CombatReviewScreen.StorageResult(StorageUiText.accepted(updated.result()),StorageUiText.result(updated.result(),kind)));
        }
        CombatReviewScreen.StorageActions actions(UUID source){return new CombatReviewScreen.StorageActions(){
            public Set<CombatReviewScreen.StorageAction> capabilities(){return Set.of(CombatReviewScreen.StorageAction.SAVE,CombatReviewScreen.StorageAction.DELETE,CombatReviewScreen.StorageAction.EXPORT);}
            public CompletableFuture<CombatReviewScreen.StorageResult> run(CombatReviewScreen.StorageAction requested,UUID actual){
                if(!source.equals(actual))return CompletableFuture.completedFuture(new CombatReviewScreen.StorageResult(false,UiText.tr("expertpvp.ui.match_context_changed_f17abce5")));
                return switch(requested){
                    case SAVE->perform(()->app.replayStorage().save(view().id(),view().revision()),StorageUiText.Action.SAVE);
                    case DELETE->{saveFailed=false;yield perform(()->app.replayStorage().delete(view().id(),view().revision()),StorageUiText.Action.DELETE);}
                    case EXPORT->{if(notesPending())yield CompletableFuture.completedFuture(new CombatReviewScreen.StorageResult(false,UiText.tr("expertpvp.ui.wait_for_notes_to_save_before_export_ca7879b0")));coordinator.openExport(Minecraft.getInstance().screen,view().id());yield CompletableFuture.completedFuture(new CombatReviewScreen.StorageResult(true,UiText.tr("expertpvp.ui.export_options_opened_669c92c3")));}
                };
            }
        };}
        void poll(){if(closed||action==null||!action.isDone())return;var done=action;action=null;try{var update=done.join();snapshot.close();snapshot=update.snapshot();notice=StorageUiText.result(update.result(),actionKind);if(recoveryPending&&update.result().completed()){notice=UiText.tr("expertpvp.ui.a_recovered_copy_was_created_in_the_library_original_9b814401");refresh(null);}if(savePending)saveFailed=!StorageUiText.saveProtected(update.result());coordinator.updateStoredManifest(availableManifest());}catch(CompletionException failure){if(savePending)saveFailed=true;notice=UiText.tr("expertpvp.ui.operation_not_confirmed_2af51d99")+message(failure);}savePending=false;recoveryPending=false;}
        public void closed(){close(true);}
        void close(boolean reviewed){
            if(closed)return;closed=true;if(active==this)active=null;
            snapshot.close();if(projection!=null)projection.close();if(storedSummary!=null)storedSummary.close();if(importedNotes!=null)importedNotes.close();
            if(action!=null){var pending=action;boolean save=savePending;pending.whenComplete((updated,failure)->{boolean unconfirmedSave=save&&(failure!=null||updated==null||!StorageUiText.saveProtected(updated.result()));if(updated!=null)updated.close();if(unconfirmedSave)permit.retainCloseUncertain("SAVE_NOT_CONFIRMED");else if(reviewed)permit.dismiss();else permit.close();});}
            else if(saveFailed)permit.retainCloseUncertain("SAVE_NOT_CONFIRMED");else if(reviewed)permit.dismiss();else permit.close();
        }
    }
    void closeForMatch(){boolean owns=active!=null||operation!=null||statisticsOwner!=null;if(statisticsScanCancelled!=null)statisticsScanCancelled.set(true);cancelPending(false);if(active!=null)active.close(true);if(statisticsOwner!=null){statisticsOwner.close();statisticsOwner=null;}if(owns)Minecraft.getInstance().setScreen(null);}
    @Override public void close(){if(closed)return;closed=true;if(statisticsScanCancelled!=null)statisticsScanCancelled.set(true);cancelPending(false);if(listing!=null){listing.thenAccept(ReplayStorageService.PageSnapshot::close);listing=null;}if(statisticsListing!=null){statisticsListing.thenAccept(MatchSummaryStore.SummaryPage::close);statisticsListing=null;}if(statisticsPage!=null){statisticsPage.close();statisticsPage=null;}if(statisticsOwner!=null){statisticsOwner.close();statisticsOwner=null;}if(active!=null)active.close(true);if(listCharge!=null){listCharge.close();listCharge=null;}listed=Map.of();}
}
