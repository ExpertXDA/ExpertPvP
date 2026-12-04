package dev.expertpvp.duel.lifecycle;

import dev.expertpvp.timeline.TimelineStamp;
import java.util.*;

/** Immutable domain boundary. It contains no replay, analytics, Minecraft or raw chat object. */
public record LifecycleEvent(Kind kind,UUID matchId,Long roundId,Long epochId,TimelineStamp stamp,
                             ProfileRef profile,Evidence evidence,List<Participant> participants,
                             Outcome outcome,EndReason reason,boolean partial) {
    public enum Kind { ACCEPTED,MATCH_START,ROUND_START,ROUND_END,MATCH_END,CANCEL,DISCONNECT,LEVEL_CHANGE,UNKNOWN,CONFLICT,MANUAL_START,MANUAL_END }
    public enum Outcome { UNKNOWN,WIN,LOSS,DRAW }
    public enum EndReason { NONE,OBSERVED,MANUAL,CANCELLED,INTERRUPTED,SUPERSEDED,END_UNOBSERVED,PROFILE_CONFLICT,LEVEL_CHANGE,RESOURCE_LIMIT }
    public enum Source { SYSTEM,TITLE,SUBTITLE,ACTIONBAR,SCOREBOARD,MANUAL,CONNECTION,LEVEL,CONFIG }
    public record ProfileRef(String id,int version) {
        public ProfileRef { Objects.requireNonNull(id);if(version<1)throw new IllegalArgumentException("Profile version must be positive"); }
    }
    public record Evidence(Source source,String ruleId,Long sourceInputId,float confidence) {
        public Evidence {
            Objects.requireNonNull(source);ruleId=ruleId==null?"":ruleId;
            if(sourceInputId!=null&&sourceInputId<0||!Float.isFinite(confidence)||confidence<0||confidence>1)throw new IllegalArgumentException("Invalid lifecycle evidence");
        }
    }
    public record Participant(UUID uuid,String displayName) {
        public Participant { Objects.requireNonNull(uuid);if(displayName!=null&&displayName.length()>128)throw new IllegalArgumentException("Participant name cap"); }
    }
    public LifecycleEvent {
        Objects.requireNonNull(kind);Objects.requireNonNull(stamp);Objects.requireNonNull(evidence);
        Objects.requireNonNull(outcome);Objects.requireNonNull(reason);participants=List.copyOf(participants);
        if(participants.size()>16||roundId!=null&&roundId<1||epochId!=null&&epochId<1)throw new IllegalArgumentException("Lifecycle admission cap");
    }
}
