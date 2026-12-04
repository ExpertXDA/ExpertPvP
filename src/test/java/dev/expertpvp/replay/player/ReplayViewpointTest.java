package dev.expertpvp.replay.player;

import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.p0.ReplayCamera;
import dev.expertpvp.replay.playback.SpatialInterpolation.SpatialPose;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class ReplayViewpointTest {
    private static EntityFields fields(Pose pose,float scale){return new EntityFields(null,null,null,null,pose,null,null,scale,null,null,null);}
    @Test void nativeAvatarEyeHeightsRespectPoseAndSleepDoesNotScale(){
        assertEquals(1.62f,ReplayViewpoint.eyeHeight(fields(Pose.STANDING,1)),.00001);
        assertEquals(2.54f,ReplayViewpoint.eyeHeight(fields(Pose.CROUCHING,2)),.00001);
        for(Pose pose:new Pose[]{Pose.SWIMMING,Pose.FALL_FLYING,Pose.SPIN_ATTACK})assertEquals(.2f,ReplayViewpoint.eyeHeight(fields(pose,.5f)),.00001);
        assertEquals(.2f,ReplayViewpoint.eyeHeight(fields(Pose.SLEEPING,2)),.00001);
    }
    @Test void followUsesRecordedHeadRotationAndRelativeOriginWithOwnCameraConvention(){
        var camera=new ReplayCamera(256,-128,256,512);
        ReplayViewpoint.apply(camera,new SpatialPose(129,70,-124,20.,30.,10.,65.),fields(Pose.CROUCHING,1),128,64,-128);
        var result=camera.snapshot();assertEquals(1,result.x());assertEquals(7.27,result.y(),.00001);assertEquals(4,result.z());assertEquals(-65,result.yaw());assertEquals(-30,result.pitch());
        ReplayViewpoint.apply(camera,new SpatialPose(0,0,0,25.,null,null,null),fields(Pose.STANDING,1),0,0,0);
        assertEquals(-25,camera.snapshot().yaw());assertEquals(0,camera.snapshot().pitch());
    }
}
