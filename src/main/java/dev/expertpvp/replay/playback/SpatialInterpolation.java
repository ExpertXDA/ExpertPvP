package dev.expertpvp.replay.playback;

import dev.expertpvp.replay.model.EprjModel.*;
import java.util.Optional;

/** Interpolates only explicitly known spatial channels, never discrete equipment/pose/animation state. */
public final class SpatialInterpolation {
    public record SpatialPose(double x,double y,double z,Double yaw,Double pitch,Double bodyYaw,Double headYaw){}
    private SpatialInterpolation(){}
    public static Optional<SpatialPose> pose(SceneSnapshot scene,TrackRef track){
        EntityState state=scene.entities().get(track);if(state==null||scene.epoch()==null)return Optional.empty();
        AbsolutePose absolute=state.absolutePose();
        if(absolute!=null)return Optional.of(new SpatialPose(absolute.x(),absolute.y(),absolute.z(),ReplayMath.yawDegrees(absolute.yaw()),
            ReplayMath.pitchDegrees(absolute.pitch()),ReplayMath.yawDegrees(absolute.bodyYaw()),ReplayMath.yawDegrees(absolute.headYaw())));
        Position p=state.fields().position();if(p==null)return Optional.empty();
        Rotation r=state.fields().rotation();BodyHead h=state.fields().bodyHead();EpochBegin epoch=scene.epoch();
        return Optional.of(new SpatialPose(ReplayMath.position(p.xQ(),epoch.originX()),ReplayMath.position(p.yQ(),epoch.originY()),ReplayMath.position(p.zQ(),epoch.originZ()),
            r==null?null:ReplayMath.yawDegrees(r.yaw()),r==null?null:ReplayMath.pitchDegrees(r.pitch()),
            h==null?null:ReplayMath.yawDegrees(h.bodyYaw()),h==null?null:ReplayMath.yawDegrees(h.headYaw())));
    }
    public static Optional<SpatialPose> between(SceneSnapshot before,SceneSnapshot after,TrackRef track,Stamp selected){
        if(selected.compareTo(before.stamp())<0||selected.compareTo(after.stamp())>0)throw new IllegalArgumentException("Selected stamp outside interpolation interval");
        if(selected.compareTo(after.stamp())==0)return pose(after,track);
        Optional<SpatialPose> first=pose(before,track);
        if(!SceneSnapshot.canInterpolate(before,after,track)||after.stamp().timeUs()==before.stamp().timeUs()
            ||selected.timeUs()==after.stamp().timeUs())return first;
        SpatialPose a=first.orElseThrow(),b=pose(after,track).orElseThrow();
        double f=(selected.timeUs()-before.stamp().timeUs())/(double)(after.stamp().timeUs()-before.stamp().timeUs());
        return Optional.of(new SpatialPose(ReplayMath.interpolate(a.x,b.x,f),ReplayMath.interpolate(a.y,b.y,f),ReplayMath.interpolate(a.z,b.z,f),
            angle(a.yaw,b.yaw,f),linear(a.pitch,b.pitch,f),angle(a.bodyYaw,b.bodyYaw,f),angle(a.headYaw,b.headYaw,f)));
    }
    public static double animationPhase(Animation animation,long selectedTimeUs){
        if(selectedTimeUs<animation.startTimeUs())return animation.phase();
        if(animation.durationUs()==0)return animation.phase();
        return Math.clamp(animation.phase()+(selectedTimeUs-animation.startTimeUs())/(double)animation.durationUs(),0,1);
    }
    private static Double angle(Double a,Double b,double f){return a==null||b==null?a:ReplayMath.interpolateYaw(a,b,f);}
    private static Double linear(Double a,Double b,double f){return a==null||b==null?a:ReplayMath.interpolate(a,b,f);}
}
