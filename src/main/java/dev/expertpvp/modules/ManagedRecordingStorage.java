package dev.expertpvp.modules;

import dev.expertpvp.replay.capture.FrameSink;
import dev.expertpvp.replay.model.EprjModel.Reason;
import dev.expertpvp.replay.storage.*;
import dev.expertpvp.replay.storage.library.ReplayStorageService;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Worker-safe bridge: async ownership precedes sampling; client shutdown never waits for disk. */
public final class ManagedRecordingStorage implements RecordingStorage,AutoCloseable {
    private final ReplayStorageService storage;
    private final ConcurrentMap<UUID,ReplayStorageService.WritePermit> writes=new ConcurrentHashMap<>();
    private final ConcurrentMap<UUID,Usage> usages=new ConcurrentHashMap<>();
    private final AtomicInteger admissions=new AtomicInteger();
    private final AtomicBoolean closing=new AtomicBoolean();
    private final Object admissionLock=new Object();
    public ManagedRecordingStorage(ReplayStorageService storage){this.storage=Objects.requireNonNull(storage);}
    public FrameSink.Factory frameFactory(){return(request,settings,budget)->{
        var permit=writes.get(request.header().recordingId());
        if(permit==null||!permit.path().equals(request.targetEprj().toAbsolutePath().normalize()))throw new IOException("RECORDING_STORAGE_ADMISSION_REQUIRED");
        return FrameSink.wrap(new EprjJournalWriter(request.targetEprj(),request.header(),settings.storageLimits(),EprjJournalWriter.FaultInjector.NONE,budget,permit.createJournalIo()));
    };}
    @Override public CompletableFuture<Permit> admit(Request request){
        Usage usage;
        synchronized(admissionLock){
            if(closing.get())return CompletableFuture.failedFuture(new IOException("RECORDING_STORAGE_CLOSED"));
            admissions.incrementAndGet();usage=usages.computeIfAbsent(request.sourceMatchId(),Usage::new);usage.pending.incrementAndGet();
        }
        var outward=new CompletableFuture<Permit>();
        storage.beginWrite(request.recordingId(),request.sourceMatchId(),request.quotaBytes()).thenCompose(permit->{
                if(writes.putIfAbsent(permit.recordingId(),permit)!=null){permit.close();throw new CompletionException(new IOException("DUPLICATE_WRITE_OWNER"));}
                var owned=new ManagedPermit(permit);
                return usage.ready().handle((unused,failure)->{if(failure!=null){owned.unused();throw new CompletionException(failure);}return (Permit)owned;});
        }).whenComplete((permit,failure)->{
            try{if(failure!=null)outward.completeExceptionally(failure);else if(!outward.complete(permit))permit.unused();}
            finally{usage.pending.decrementAndGet();usage.discardIfUnused();admissions.decrementAndGet();closeWhenReleased();}
        });
        return outward;
    }
    /** One OS view lease protects previous segments throughout rotation/admission gaps. */
    private final class Usage {
        final UUID source;final AtomicInteger pending=new AtomicInteger();
        CompletableFuture<ReplayStorageService.ReviewPermit> acquired;boolean ended;final AtomicBoolean releasing=new AtomicBoolean();
        Usage(UUID source){this.source=source;}
        synchronized CompletableFuture<Void> ready(){
            if(ended)return CompletableFuture.completedFuture(null);
            if(acquired==null){acquired=storage.acquireReview(source);acquired.whenComplete((permit,failure)->{if(failure==null){synchronized(this){if(ended)release(permit);}}});}
            return acquired.thenApply(permit->null);
        }
        synchronized void end(){ended=true;if(acquired!=null)acquired.thenAccept(this::release);else discardIfUnused();}
        private void release(ReplayStorageService.ReviewPermit permit){
            if(!releasing.compareAndSet(false,true))return;permit.close();
            permit.closedFuture().whenComplete((unused,failure)->{if(failure==null)usages.remove(source,this);closeWhenReleased();});
        }
        synchronized void discardIfUnused(){if(pending.get()==0&&(acquired==null||acquired.isCompletedExceptionally()))usages.remove(source,this);}
    }
    @Override public void matchEnded(UUID sourceMatchId){var usage=usages.get(sourceMatchId);if(usage!=null)usage.end();}
    private final class ManagedPermit implements Permit {
        private final ReplayStorageService.WritePermit permit;
        private final AtomicBoolean consumed=new AtomicBoolean();
        ManagedPermit(ReplayStorageService.WritePermit permit){this.permit=permit;}
        public UUID recordingId(){return permit.recordingId();}
        public long quotaBytes(){return permit.quotaBytes();}
        private CompletableFuture<Void> release(){
            permit.close();
            return permit.closedFuture().whenComplete((unused,failure)->{
                if(failure==null)writes.remove(permit.recordingId(),permit);
                closeWhenReleased();
            });
        }
        public void unused(){if(consumed.compareAndSet(false,true))release();}
        public void failedCompletion(){unused();}
        public CompletableFuture<Void> publish(ReplayRecordingController.ClosedSegment segment,MatchManifest grouping){
            if(!consumed.compareAndSet(false,true))return CompletableFuture.failedFuture(new IOException("WRITE_PUBLICATION_ALREADY_REQUESTED"));
            if(!segment.context().recordingId().equals(permit.recordingId())){release();return CompletableFuture.failedFuture(new IOException("WRITE_PUBLICATION_IDENTITY_MISMATCH"));}
            var publication=storage.publishWrite(permit,new ReplayStorageService.ClosedSegment(Reason.UNSPECIFIED));
            CompletableFuture<Void> published=publication.thenCompose(result->{
                if(!result.completed())return CompletableFuture.failedFuture(new IOException("CATALOG_PUBLICATION_"+result.code()));
                if(grouping==null)return CompletableFuture.completedFuture(null);
                return storage.saveGrouping(grouping).thenCompose(grouped->grouped.completed()?CompletableFuture.completedFuture(null):CompletableFuture.failedFuture(new IOException("GROUPING_PUBLICATION_"+grouped.code())));
            });
            var complete=new CompletableFuture<Void>();
            published.whenComplete((unused,failure)->release().whenComplete((released,closeFailure)->{
                Throwable error=failure==null?closeFailure:failure;
                if(failure!=null&&closeFailure!=null)failure.addSuppressed(closeFailure);
                if(error==null)complete.complete(null);else complete.completeExceptionally(error);
            }));
            return complete;
        }
    }
    private void closeWhenReleased(){if(closing.get()&&admissions.get()==0&&writes.isEmpty()&&usages.isEmpty())storage.close();}
    /** Existing capture completion callbacks retire writes before the service stops admission. */
    @Override public void close(){synchronized(admissionLock){closing.set(true);}for(var usage:usages.values())usage.end();closeWhenReleased();}
}
