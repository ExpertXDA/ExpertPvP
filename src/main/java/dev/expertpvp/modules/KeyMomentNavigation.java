package dev.expertpvp.modules;

import dev.expertpvp.analytics.AnalyticsModel.KeyMoment;
import dev.expertpvp.analytics.AnalyticsModel.MomentKind;
import java.util.*;

/** Pure stable-reference resolution. It performs no IO and never changes raw timestamps or annotations. */
public final class KeyMomentNavigation {
    private KeyMomentNavigation(){ }
    public enum Action {DETAILS,SEEK}
    public enum Reason {NONE,NO_MANIFEST,NO_SELECTED_ROUND,OUTSIDE_SELECTED_ROUNDS,NO_RECORDING_FOR_SOURCE,
                        OUTSIDE_RECORDED_INTERVAL,SOURCE_EVENT_OUTSIDE_RECORDED_INTERVAL,AMBIGUOUS_RECORDING}
    public record Target(Action action,Reason reason,UUID sourceMatchId,UUID momentId,UUID recordingId,String fileName,
                         long timeUs,Long eventSeq,boolean partial){
        public Target{
            Objects.requireNonNull(action);Objects.requireNonNull(reason);Objects.requireNonNull(sourceMatchId);Objects.requireNonNull(momentId);
            if(timeUs<0||eventSeq!=null&&eventSeq<1)throw new IllegalArgumentException("Invalid navigation cursor");
            if(action==Action.SEEK){if(reason!=Reason.NONE||recordingId==null||!Objects.equals(fileName,recordingId+".eprj"))throw new IllegalArgumentException("Invalid seek recording reference");}
            else if(reason==Reason.NONE||recordingId!=null||fileName!=null)throw new IllegalArgumentException("Invalid unavailable navigation result");
        }
        public boolean canSeek(){return action==Action.SEEK;}
    }
    public static Target resolve(UUID sourceMatchId,KeyMoment moment,MatchManifest manifest){
        Objects.requireNonNull(sourceMatchId);Objects.requireNonNull(moment);
        if(manifest==null)return details(Reason.NO_MANIFEST,sourceMatchId,moment,false);
        boolean completeMatchEnd=manifest.operation().equals("RECORDED")&&moment.kind()==MomentKind.MATCH_END;
        List<MatchManifest.RoundRef> selected=manifest.rounds().stream().filter(round->round.sourceMatchId().equals(sourceMatchId)
            &&(moment.roundId()==null||round.roundId()==moment.roundId())).toList();
        if(!completeMatchEnd&&selected.isEmpty())return details(Reason.NO_SELECTED_ROUND,sourceMatchId,moment,manifest.partial());
        long time=moment.stamp().timeUs();
        if(!completeMatchEnd&&selected.stream().noneMatch(round->time>=round.startUs()&&(round.endUs()==null||time<=round.endUs())))
            return details(Reason.OUTSIDE_SELECTED_ROUNDS,sourceMatchId,moment,manifest.partial());
        List<MatchManifest.SegmentRef> source=manifest.segments().stream().filter(segment->segment.sourceMatchId().equals(sourceMatchId)).toList();
        if(source.isEmpty())return details(Reason.NO_RECORDING_FOR_SOURCE,sourceMatchId,moment,manifest.partial());
        List<MatchManifest.SegmentRef> intervals=source.stream().filter(segment->time>=segment.startUs()&&time<=segment.endUs()).toList();
        if(intervals.isEmpty())return details(Reason.OUTSIDE_RECORDED_INTERVAL,sourceMatchId,moment,manifest.partial());
        // A manual annotation's editStamp is not a primary replay event. Null source ref always stays time-only.
        Long sourceSequence=moment.sourceEventSeq();
        List<MatchManifest.SegmentRef> candidates=intervals.stream().filter(segment->sourceSequence==null||sourceSequence>=segment.firstEventSeq()&&sourceSequence<=segment.lastEventSeq()).toList();
        if(candidates.isEmpty())return details(Reason.SOURCE_EVENT_OUTSIDE_RECORDED_INTERVAL,sourceMatchId,moment,manifest.partial());
        if(candidates.size()!=1)return details(Reason.AMBIGUOUS_RECORDING,sourceMatchId,moment,manifest.partial());
        var candidate=candidates.getFirst();return new Target(Action.SEEK,Reason.NONE,sourceMatchId,moment.eventId(),candidate.recordingId(),candidate.fileName(),time,sourceSequence,manifest.partial()||candidate.partial());
    }
    private static Target details(Reason reason,UUID sourceMatchId,KeyMoment moment,boolean partial){
        return new Target(Action.DETAILS,reason,sourceMatchId,moment.eventId(),null,null,moment.stamp().timeUs(),moment.sourceEventSeq(),partial);
    }
}
