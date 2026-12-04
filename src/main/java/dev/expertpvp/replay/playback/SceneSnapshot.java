package dev.expertpvp.replay.playback;

import dev.expertpvp.replay.model.EprjModel.*;
import java.util.*;

/** Immutable logical state, not game/render objects. Pages and unchanged COW cells can be shared. */
public record SceneSnapshot(Stamp stamp,EpochBegin epoch,Long roundId,
                            Map<SectionPos,Section> sections,Map<TrackRef,EntityState> entities,
                            List<MatchRoundEvent> boundaries,List<VisualEvent> visuals,List<GapEvent> gaps,
                            long estimatedManagedBytes) {
    public static final Comparator<SectionPos> SECTION_ORDER=Comparator.comparingInt(SectionPos::x)
        .thenComparingInt(SectionPos::y).thenComparingInt(SectionPos::z);
    public static final Comparator<TrackRef> TRACK_ORDER=Comparator.comparingLong(TrackRef::trackId).thenComparingLong(TrackRef::generation);
    public SceneSnapshot {
        Objects.requireNonNull(stamp);
        sections=Map.copyOf(sections);entities=Map.copyOf(entities);
        boundaries=List.copyOf(boundaries);visuals=List.copyOf(visuals);gaps=List.copyOf(gaps);
    }
    public record Section(SectionState assignment,SectionPage sourcePage,SectionCells cells,boolean dirty){
        public Section{Objects.requireNonNull(assignment);Objects.requireNonNull(sourcePage);Objects.requireNonNull(cells);}
    }
    public String canonicalHash(){return SceneHasher.hash(this);}
    /** Discrete state is always left-continuous; only known spatial fields can be interpolated. */
    public static boolean canInterpolate(SceneSnapshot before,SceneSnapshot after,TrackRef track){
        if(before.epoch==null||after.epoch==null||before.epoch.epochId()!=after.epoch.epochId())return false;
        EntityState a=before.entities.get(track),b=after.entities.get(track);
        if(a==null||b==null||a.epochId()!=b.epochId()||!a.spawn().equals(b.spawn())||a.teleportEventSeq()!=b.teleportEventSeq())return false;
        if(a.fields().position()==null&&a.absolutePose()==null||b.fields().position()==null&&b.absolutePose()==null)return false;
        return before.gaps.equals(after.gaps);
    }
}
