package dev.expertpvp.replay.player;

import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.p0.ReplayCamera;
import dev.expertpvp.replay.playback.SpatialInterpolation.SpatialPose;

/** Recorded avatar eye position; FOV and camera bob are not present in EPRJ 1. */
public final class ReplayViewpoint {
    private ReplayViewpoint() { }
    public static float eyeHeight(EntityFields fields) {
        Pose pose=fields.pose()==null?Pose.STANDING:fields.pose();
        if(pose==Pose.SLEEPING)return .2f;
        float base=switch(pose){case CROUCHING->1.27f;case SWIMMING,FALL_FLYING,SPIN_ATTACK->.4f;default->1.62f;};
        return base*(fields.scale()==null?1:fields.scale());
    }
    public static void apply(ReplayCamera camera,SpatialPose pose,EntityFields fields,double originX,double originY,double originZ) {
        Double yaw=pose.headYaw()==null?pose.yaw():pose.headYaw();
        camera.pose((float)(pose.x()-originX),(float)(pose.y()-originY+eyeHeight(fields)),(float)(pose.z()-originZ),
            yaw==null?0:-yaw.floatValue(),pose.pitch()==null?0:-pose.pitch().floatValue(),camera.snapshot().fov());
    }
}
