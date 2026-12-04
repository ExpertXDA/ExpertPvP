package dev.expertpvp.replay.diagnostic;

import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.p0.ReplayCamera;
import dev.expertpvp.replay.playback.SceneSnapshot;
import org.junit.jupiter.api.Test;
import java.nio.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Regression of recorded native pose semantics. GPU/native pixel proofs remain separate. */
final class RecordedDiagnosticGeometryTest {
    private static final TrackRef TRACK=new TrackRef(1,0);
    private static final ReplayCamera.Snapshot CAMERA=new ReplayCamera.Snapshot(7,6,10,0,0,58);
    private static SceneSnapshot scene(String key,VisualData visual,int yaw,AbsolutePose teleport,long age,long fidelity){
        EntityFields fields=new EntityFields(new Position(0,0,0),new Rotation(yaw,0),new BodyHead(yaw,yaw),new Velocity(0,0,0),null,0,
            new Bounds(-.3f,0,-.3f,.3f,.5f,.3f),1f,age,null,fidelity);
        var spawn=new EntitySpawn(TRACK,1,1,42,null,fields);
        var state=new EntityState(spawn,fields,Map.of(),List.of(),teleport,teleport==null?0:3,new Stamp(0,3,0));
        return new SceneSnapshot(new Stamp(0,3,0),new EpochBegin(1,"minecraft:overworld",0,0,0,Reason.MANUAL,null),null,
            Map.of(),Map.of(TRACK,state),List.of(),List.of(new VisualEvent(VisualScope.TRACK,TRACK,null,null,new VisualAttachment(key.equals("minecraft:item")?"expertpvp:item":"expertpvp:projectile",1,visual))),List.of(),0);
    }
    private static ReplayDiagnosticGeometry geometry(SceneSnapshot scene,String type){
        return new ReplayDiagnosticGeometry(scene,Map.of(),Map.of(1,new TypeDefinition(1,type,"expertpvp:test",1,0)),Map.of(),0,0,0);
    }
    private static double[] bounds(ReplayDiagnosticGeometry geometry){
        var mesh=geometry.actors(0,CAMERA,ByteBuffer.allocate(256*1024));
        ByteBuffer data=mesh.vertices().duplicate().order(ByteOrder.nativeOrder());
        double[] bounds={Double.POSITIVE_INFINITY,Double.POSITIVE_INFINITY,Double.POSITIVE_INFINITY,Double.NEGATIVE_INFINITY,Double.NEGATIVE_INFINITY,Double.NEGATIVE_INFINITY};
        for(int vertex=0;vertex<mesh.vertexCount();vertex++)for(int axis=0;axis<3;axis++){
            float p=data.getFloat(vertex*20+axis*4);bounds[axis]=Math.min(bounds[axis],p);bounds[axis+3]=Math.max(bounds[axis+3],p);
        }
        assertTrue(mesh.vertexCount()>0);return bounds;
    }
    @Test void embeddedArrowKeepsRecordedYawWhenVelocityIsZero(){
        var scene=scene("minecraft:arrow",new ProjectileVisual(ProjectileKind.ARROW,null,false,false,0f),16384,null,0,0);
        try(var geometry=geometry(scene,"minecraft:arrow")){
            double[] b=bounds(geometry);assertTrue(b[3]-b[0]>.9,"Native projectile yaw90 must align shaft along +X even when embedded");
            assertTrue(b[5]-b[2]<.3,"A zero velocity must not reset shaft to +Z");
        }
    }
    @Test void projectileAbsoluteTeleportPoseOverridesOlderSampleRotation(){
        var scene=scene("minecraft:arrow",new ProjectileVisual(ProjectileKind.ARROW,null,false,false,0f),16384,new AbsolutePose(0,0,0,32768,0,0,0),0,0);
        try(var geometry=geometry(scene,"minecraft:arrow")){
            double[] b=bounds(geometry);assertTrue(b[5]-b[2]>.9);assertTrue(b[3]-b[0]<.3);
            assertTrue(b[2]<-.5,"Yaw180 tip must face -Z");
        }
    }
    @Test void itemBobOffsetIsAPhaseAndCannotRaiseTheModelByPiBlocks(){
        var scene=scene("minecraft:item",new ItemVisual(1,1,1,0,(float)Math.PI,0),0,null,0,0);
        try(var geometry=geometry(scene,"minecraft:item")){
            double[] b=bounds(geometry);assertEquals(.3,(b[1]+b[4])/2,1e-5);assertTrue(b[4]<.5);
        }
    }
    @Test void missingResourceFidelityRetainsItsSpecificIndicator(){
        var scene=scene("minecraft:item",new ItemVisual(1,1,1,0,0,0),0,null,0,Fidelity.MISSING_RESOURCE.bit()|Fidelity.MISSING_SKIN.bit());
        try(var geometry=geometry(scene,"minecraft:item")){
            bounds(geometry);assertTrue(geometry.fidelity().contains("MISSING_RESOURCE"));assertTrue(geometry.fidelity().contains("MISSING_SKIN"));
        }
    }
    @Test void frozenSnapshotCannotBeRelabelledAtAnotherTimelineTime(){
        var scene=scene("minecraft:arrow",new ProjectileVisual(ProjectileKind.ARROW,null,false,false,0f),0,null,0,0);
        try(var geometry=geometry(scene,"minecraft:arrow")){
            assertThrows(IllegalArgumentException.class,()->geometry.actors(1,CAMERA,ByteBuffer.allocate(256*1024)));
            assertDoesNotThrow(()->geometry.actors(scene.stamp().timeUs(),CAMERA,ByteBuffer.allocate(256*1024)));
        }
    }
}
