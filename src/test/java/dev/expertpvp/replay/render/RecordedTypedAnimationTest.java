package dev.expertpvp.replay.render;

import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.playback.SceneMaterializer;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RecordedTypedAnimationTest {
    private static final TrackRef TRACK=new TrackRef(1,0);
    private static SceneMaterializer start(){
        var reducer=new SceneMaterializer(id->{throw new AssertionError("No block pages in this fixture");});
        reducer.accept(new TimedEvent(new Stamp(0,1,0),new EpochBegin(1,"minecraft:overworld",0,0,0,Reason.MANUAL,null)));
        var fields=new EntityFields(new Position(0,0,0),new Rotation(0,0),new BodyHead(0,0),null,Pose.STANDING,null,null,1f,20_000L,null,0L);
        reducer.accept(new TimedEvent(new Stamp(20_000,2,0),new EntitySpawn(TRACK,1,1,null,null,fields)));return reducer;
    }
    @Test void validNewTntVisualDoesNotDoubleAdvanceFromAnOlderPositionSample(){
        var reducer=start();reducer.accept(new TimedEvent(new Stamp(3_000_000,3,60),new VisualEvent(VisualScope.TRACK,TRACK,null,null,new VisualAttachment("expertpvp:tnt",1,new TntVisual(3_000_000L,null)))));
        var scene=reducer.snapshot();assertEquals(20_000,scene.entities().get(TRACK).lastStamp().timeUs());
        var current=(TntVisual)scene.visuals().getFirst().attachment().data();assertEquals(3_000_000,RecordedTypedAnimation.tntRemainingUs(current).orElseThrow());
        assertTrue(RecordedTypedAnimation.tntRemainingUs(new TntVisual(null,null)).isEmpty());
    }
    @Test void visualOnlyItemAndCrystalChangesHoldObservedPhaseAndAgeWithoutInventedElapsedTime(){
        var reducer=start();var item=new ItemVisual(1,1,1,17,.4f,.25f);
        reducer.accept(new TimedEvent(new Stamp(5_000_000,3,100),new VisualEvent(VisualScope.TRACK,TRACK,null,null,new VisualAttachment("expertpvp:item",1,item))));
        var scene=reducer.snapshot();var entity=scene.entities().get(TRACK);assertEquals(20_000,entity.lastStamp().timeUs());
        assertEquals(.4,RecordedTypedAnimation.itemAgeTicks(entity),1e-10);assertEquals(Math.PI/2,RecordedTypedAnimation.itemSpinRadians(item),1e-10);
        assertEquals(30,RecordedTypedAnimation.crystalAgeTicks(entity,new CrystalVisual(true,null,.25f)));
    }
}
