package dev.expertpvp.modules;

import java.util.*;
import java.util.concurrent.CompletableFuture;

/** Async disk admission before any native sampler starts. Analytics has no dependency on this interface. */
public interface RecordingStorage {
    /** quotaBytes is the ceiling for the whole logical match, not a fresh per-segment allowance. */
    record Request(UUID recordingId,UUID sourceMatchId,long quotaBytes) {
        public Request { Objects.requireNonNull(recordingId);Objects.requireNonNull(sourceMatchId);if(quotaBytes<1)throw new IllegalArgumentException("quota"); }
    }
    interface Permit {
        UUID recordingId();
        /** Physical byte allowance remaining for this admitted segment. */
        default long quotaBytes(){return Long.MAX_VALUE;}
        /** No writer was started: enqueue retirement; never wait or perform client-thread IO. */
        void unused();
        /** Capture completion failed; retire conservatively, retaining any uncertain physical close. */
        default void failedCompletion(){unused();}
        /** Called only after capture completion, with immutable logical grouping. */
        CompletableFuture<Void> publish(ReplayRecordingController.ClosedSegment segment,MatchManifest grouping);
    }
    CompletableFuture<Permit> admit(Request request);
    /** Releases logical-match usage after its final segment; it does not mark a user review dismissed. */
    default void matchEnded(UUID sourceMatchId) { }
    /** Pure-domain/test composition. Production installs managed storage explicitly. */
    RecordingStorage INTERNAL=request->CompletableFuture.completedFuture(new Permit(){
        public UUID recordingId(){return request.recordingId();}
        public long quotaBytes(){return request.quotaBytes();}
        public void unused() { }
        public CompletableFuture<Void> publish(ReplayRecordingController.ClosedSegment segment,MatchManifest grouping){return CompletableFuture.completedFuture(null);}
    });
}
