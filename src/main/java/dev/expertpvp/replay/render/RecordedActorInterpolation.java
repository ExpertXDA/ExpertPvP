package dev.expertpvp.replay.render;

import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.playback.ReplayMath;
import dev.expertpvp.replay.playback.SceneSnapshot;
import dev.expertpvp.replay.playback.SpatialInterpolation;
import dev.expertpvp.replay.playback.SpatialInterpolation.SpatialPose;
import java.util.Optional;
import java.util.Set;
import dev.expertpvp.replay.capture.platform.NativeHumanoidAnimationV1;

/** Source sample timestamps, not the selected scene cursor, determine the fraction. */
public final class RecordedActorInterpolation {
    private RecordedActorInterpolation(){}
    public static Optional<SpatialPose> pose(RenderSceneLease lease,TrackRef track,Stamp selected,Set<String> fidelity){
        SceneSnapshot before=lease.before(),after=lease.after();Optional<SpatialPose> first=SpatialInterpolation.pose(before,track);
        if(after==null||!SceneSnapshot.canInterpolate(before,after,track)||first.isEmpty())return first;
        EntityState a=before.entities().get(track),b=after.entities().get(track);
        Stamp from=lease.beforeSpatialStamps().get(track),to=lease.afterSpatialStamps().get(track);
        if(from==null)from=nativeSample(before,track);if(to==null)to=nativeSample(after,track);
        if(from==null||to==null){from=a.lastStamp();to=b.lastStamp();fidelity.add("APPROXIMATE_SPATIAL_SAMPLE_TIME");}
        if(to.timeUs()-from.timeUs()>100_000){fidelity.add("SPATIAL_SAMPLE_GAP_HOLD");return selected.compareTo(to)>=0?SpatialInterpolation.pose(after,track):first;}
        if(selected.compareTo(to)>=0)return SpatialInterpolation.pose(after,track);
        if(to.timeUs()<=from.timeUs()||selected.timeUs()<=from.timeUs()||selected.timeUs()==to.timeUs())return first;
        SpatialPose x=first.orElseThrow(),y=SpatialInterpolation.pose(after,track).orElseThrow();
        double fraction=Math.clamp((selected.timeUs()-from.timeUs())/(double)(to.timeUs()-from.timeUs()),0,1);
        return Optional.of(new SpatialPose(ReplayMath.interpolate(x.x(),y.x(),fraction),ReplayMath.interpolate(x.y(),y.y(),fraction),ReplayMath.interpolate(x.z(),y.z(),fraction),
            yaw(x.yaw(),y.yaw(),fraction),linear(x.pitch(),y.pitch(),fraction),yaw(x.bodyYaw(),y.bodyYaw(),fraction),yaw(x.headYaw(),y.headYaw(),fraction)));
    }
    private static Stamp nativeSample(SceneSnapshot scene,TrackRef track){
        for(var visual:scene.visuals())if(track.equals(visual.track())&&NativeHumanoidAnimationV1.KEY.equals(visual.attachment().adapterKey())){
            try{
                var sample=NativeHumanoidAnimationV1.decode(visual.attachment());
                if(sample.timeUs()<=scene.stamp().timeUs()&&sample.clientTickSeq()<=scene.stamp().clientTickSeq())
                    return new Stamp(sample.timeUs(),scene.entities().get(track).lastStamp().eventSeq(),sample.clientTickSeq());
            }catch(IllegalArgumentException invalid){return null;}
        }
        return null;
    }
    private static Double yaw(Double a,Double b,double f){return a==null||b==null?a:ReplayMath.interpolateYaw(a,b,f);}
    private static Double linear(Double a,Double b,double f){return a==null||b==null?a:ReplayMath.interpolate(a,b,f);}
}
