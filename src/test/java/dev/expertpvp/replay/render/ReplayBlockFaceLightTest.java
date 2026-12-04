package dev.expertpvp.replay.render;

import org.junit.jupiter.api.Test;
import static dev.expertpvp.replay.render.ReplayBlockFaceLight.Offset.*;
import static org.junit.jupiter.api.Assertions.*;

final class ReplayBlockFaceLightTest {
    @Test void litOpaqueUpUsesAboveAirRatherThanItsDarkInterior(){
        var sample=ReplayBlockFaceLight.sample(UP,UP,1,1,true);assertEquals(UP,sample);
        int interior=ReplayBlockFaceLight.packed(0,0,0),above=ReplayBlockFaceLight.packed(0,15,0);
        assertEquals(0,interior);assertEquals(0x00F00000,above);assertNotEquals(interior,above);
    }
    @Test void declaredCullSideSelectsThatNeighborEvenForAnInsetQuad(){assertEquals(EAST,ReplayBlockFaceLight.sample(UP,EAST,.5f,.5f,false));}
    @Test void unculledOuterPlanesUseAllSixCorrectNeighbors(){
        for(var face:new ReplayBlockFaceLight.Offset[]{DOWN,NORTH,WEST})assertEquals(face,ReplayBlockFaceLight.sample(face,null,0,0,false));
        for(var face:new ReplayBlockFaceLight.Offset[]{UP,SOUTH,EAST})assertEquals(face,ReplayBlockFaceLight.sample(face,null,1,1,false));
    }
    @Test void unculledInteriorFacesRetainOwnerLight(){assertEquals(CENTRE,ReplayBlockFaceLight.sample(UP,null,.5f,.5f,false));assertEquals(CENTRE,ReplayBlockFaceLight.sample(WEST,null,.25f,.25f,false));}
    @Test void flatFullCubeFaceUsesNeighborButNonplanarFaceDoesNot(){assertEquals(UP,ReplayBlockFaceLight.sample(UP,null,.5f,.5f,true));assertEquals(CENTRE,ReplayBlockFaceLight.sample(UP,null,.5f,.75f,true));}
    @Test void ownAndQuadEmissionRemainIndependentOfNeighborSkylight(){assertEquals(0xE0,ReplayBlockFaceLight.packed(2,0,14));assertEquals(0x00F000E0,ReplayBlockFaceLight.packed(2,15,14));assertEquals(0x00A000F0,ReplayBlockFaceLight.packed(15,10,4));}
    @Test void sectionBoundaryIsNotClampedBackToTheRecordedOwner(){var step=ReplayBlockFaceLight.sample(EAST,EAST,1,1,true);assertEquals(16,15+step.x());assertEquals(0,step.y());assertEquals(0,step.z());assertThrows(IllegalArgumentException.class,()->ReplayBlockFaceLight.packed(-1,15,0),"Absent light must not silently become known zero/air; RecordedBlockView owns flagged preview fallback");assertThrows(IllegalArgumentException.class,()->ReplayBlockFaceLight.packed(0,-1,0));}
    @Test void resolvedPreviewAndKnownZeroAreNotConflated(){assertEquals(0,ReplayBlockFaceLight.packed(0,0,0));assertEquals(0x00F000F0,ReplayBlockFaceLight.packed(15,15,0));assertThrows(IllegalArgumentException.class,()->ReplayBlockFaceLight.packed(16,15,0));}
    @Test void malformedPlaneIsRejectedBeforeGpuEmission(){assertThrows(IllegalArgumentException.class,()->ReplayBlockFaceLight.sample(UP,null,Float.NaN,1,false));assertThrows(IllegalArgumentException.class,()->ReplayBlockFaceLight.sample(UP,null,1,0,false));assertThrows(IllegalArgumentException.class,()->ReplayBlockFaceLight.sample(CENTRE,null,0,0,false));}
}
