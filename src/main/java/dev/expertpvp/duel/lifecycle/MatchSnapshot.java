package dev.expertpvp.duel.lifecycle;

import java.util.UUID;
import dev.expertpvp.duel.lifecycle.LifecycleEvent.*;

/** Current bounded logical state; historical boundaries belong to subscribers, not an ever-growing list. */
public record MatchSnapshot(State state,UUID matchId,Long roundId,Long epochId,boolean roundActive,
                            long roundsStarted,long roundsEnded,Long startedUs,Long endedUs,
                            Outcome outcome,boolean partial,ProfileRef profile,String explanation) {
    public enum State { IDLE,QUEUED,COUNTDOWN,PREPARING,ACTIVE,ENDED,CANCELLED,INTERRUPTED }
    public boolean active(){return matchId!=null&&(state==State.PREPARING||state==State.ACTIVE);}
}
