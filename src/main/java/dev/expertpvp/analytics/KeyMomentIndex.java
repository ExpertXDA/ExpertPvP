package dev.expertpvp.analytics;

import dev.expertpvp.timeline.TimelineStamp;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static dev.expertpvp.analytics.AnalyticsModel.*;

/** Immutable post-match annotation edits. Original telemetry and derived moments are never rewritten. */
public final class KeyMomentIndex {
    private static final Set<MomentKind> NAVIGATION_KINDS=Set.of(MomentKind.ROUND_START,MomentKind.ROUND_END,MomentKind.MATCH_END,MomentKind.MANUAL);
    public record ManualEdit(TimelineStamp stamp,UUID noteId,boolean removed,KeyMoment note){
        public ManualEdit{Objects.requireNonNull(stamp);Objects.requireNonNull(noteId);if(!removed)Objects.requireNonNull(note);}
    }
    private final UUID matchId;
    private final TimelineStamp start,end;
    private final List<KeyMoment> baseMoments;
    private final List<ManualEdit> edits;
    public KeyMomentIndex(MatchSummary summary){this(Objects.requireNonNull(summary).matchId(),summary.start(),summary.end(),summary.moments(),List.of());}
    private KeyMomentIndex(UUID matchId,TimelineStamp start,TimelineStamp end,List<KeyMoment> baseMoments,List<ManualEdit> edits){
        this.matchId=Objects.requireNonNull(matchId);this.start=Objects.requireNonNull(start);this.end=Objects.requireNonNull(end);
        if(end.compareTo(start)<0||baseMoments.size()>32768||edits.size()>1024)throw new IllegalArgumentException("Moment index bounds");
        this.baseMoments=List.copyOf(baseMoments);this.edits=List.copyOf(edits);
    }
    /** Lightweight recording-only navigation and annotations; no summary/archive or metric reducer is constructed. */
    public static KeyMomentIndex navigationOnly(UUID matchId,TimelineStamp start,TimelineStamp end,List<KeyMoment> moments){
        Objects.requireNonNull(start);Objects.requireNonNull(end);Objects.requireNonNull(moments);if(moments.size()>8192)throw new IllegalArgumentException("Navigation moment cap8192");for(KeyMoment moment:moments){
            if(!NAVIGATION_KINDS.contains(moment.kind()))throw new IllegalArgumentException("Analytical moment in recording-only index");
            if(moment.stamp().timeUs()<start.timeUs()||moment.stamp().timeUs()>end.timeUs())throw new IllegalArgumentException("Navigation moment outside logical match");
        }
        return new KeyMomentIndex(matchId,start,end,moments,List.of());
    }
    public List<ManualEdit> edits(){return edits;}
    public List<KeyMoment> moments(){
        Map<UUID,KeyMoment> notes=new LinkedHashMap<>();for(KeyMoment moment:baseMoments)notes.put(moment.eventId(),moment);
        for(ManualEdit edit:edits){if(edit.removed())notes.remove(edit.noteId());else notes.put(edit.noteId(),edit.note());}
        List<KeyMoment> result=new ArrayList<>(notes.values());result.sort(Comparator.comparing(KeyMoment::stamp).thenComparing(KeyMoment::eventId));return List.copyOf(result);
    }
    private void validateEdit(TimelineStamp stamp){
        Objects.requireNonNull(stamp);if(edits.size()>=1024)throw new IllegalStateException("Manual moment edit cap1024");
        if(stamp.compareTo(end)<0||!edits.isEmpty()&&stamp.eventSeq()<=edits.getLast().stamp().eventSeq())throw new IllegalArgumentException("Manual edit order");
    }
    public KeyMomentIndex addManual(TimelineStamp editStamp,long targetTimeUs,Long sourceEventSeq,Long roundId,String note){
        validateEdit(editStamp);AnalyticsModel.text(note,4096);if(targetTimeUs<start.timeUs()||targetTimeUs>end.timeUs())throw new IllegalArgumentException("Manual target outside match");
        if(sourceEventSeq!=null&&(sourceEventSeq<1||sourceEventSeq>end.eventSeq()))throw new IllegalArgumentException("Manual source outside match timeline");
        UUID id=UUID.nameUUIDFromBytes((matchId+":manual:"+editStamp.eventSeq()).getBytes(StandardCharsets.UTF_8));
        TimelineStamp target=new TimelineStamp(targetTimeUs,sourceEventSeq==null?editStamp.eventSeq():sourceEventSeq,editStamp.clientTickSeq());
        KeyMoment moment=new KeyMoment(id,target,roundId,MomentKind.MANUAL,Quality.OBSERVED,Set.of(Provenance.MANUAL),null,sourceEventSeq,Map.of(),note);
        List<ManualEdit> next=new ArrayList<>(edits);next.add(new ManualEdit(editStamp,id,false,moment));return new KeyMomentIndex(matchId,start,end,baseMoments,next);
    }
    public KeyMomentIndex removeManual(UUID noteId,TimelineStamp editStamp){
        validateEdit(editStamp);Objects.requireNonNull(noteId);
        if(moments().stream().noneMatch(note->note.eventId().equals(noteId)&&note.kind()==MomentKind.MANUAL))throw new IllegalArgumentException("Only an existing manual note can be removed");
        List<ManualEdit> next=new ArrayList<>(edits);next.add(new ManualEdit(editStamp,noteId,true,null));return new KeyMomentIndex(matchId,start,end,baseMoments,next);
    }
}
