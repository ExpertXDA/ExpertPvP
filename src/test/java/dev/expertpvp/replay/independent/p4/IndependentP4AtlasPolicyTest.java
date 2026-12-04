package dev.expertpvp.replay.independent.p4;

import dev.expertpvp.replay.render.ReplayAtlasSnapshotPolicy;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Literal byte/LOD/admission oracles. No GPU handles, production roundtrip, or live atlas mutation. */
final class IndependentP4AtlasPolicyTest {
    private static final long CAP=ReplayAtlasSnapshotPolicy.MAX_BYTES;

    @Test void copyAllAvailableVanillaMipLevelsWithinTheByteBudget(){
        var blocks=ReplayAtlasSnapshotPolicy.plan(2048,2048,1,5,true,true,CAP);
        assertEquals(22_347_776,blocks.bytes());assertEquals(5,blocks.sourceMipLevels());assertEquals(5,blocks.copiedMipLevels());
        var items=ReplayAtlasSnapshotPolicy.plan(1024,512,1,1,true,true,CAP-blocks.bytes());
        assertEquals(2_097_152,items.bytes());assertEquals(1,items.copiedMipLevels());
        assertTrue(ReplayAtlasSnapshotPolicy.fits(items,blocks.bytes(),1));
    }
    @Test void mipLevelsDoNotDisplaceAnotherAtlasBaseLevel(){
        long firstBudget=ReplayAtlasSnapshotPolicy.reserveOtherBase(CAP,16_777_216,16_777_216);
        var first=ReplayAtlasSnapshotPolicy.plan(2048,2048,1,5,true,true,firstBudget);
        var second=ReplayAtlasSnapshotPolicy.plan(2048,2048,1,5,true,true,CAP-first.bytes());
        assertEquals(1,first.copiedMipLevels());
        assertEquals(1,second.copiedMipLevels());
        assertEquals(CAP,first.bytes()+second.bytes());
        assertEquals(CAP,ReplayAtlasSnapshotPolicy.reserveOtherBase(CAP,16_777_216,33_554_432));
        var rectangular=ReplayAtlasSnapshotPolicy.plan(8,2,1,4,true,true,88);
        assertEquals(3,rectangular.copiedMipLevels());
        assertEquals(88,rectangular.bytes());
    }
    @Test void exactThirtyTwoMiBLimitAndCombinedAdmissionAreInclusive(){
        var exact=ReplayAtlasSnapshotPolicy.plan(4096,2048,1,1,true,true,CAP);
        assertEquals(33_554_432,exact.bytes());assertTrue(ReplayAtlasSnapshotPolicy.fits(exact,0,0));
        assertFalse(ReplayAtlasSnapshotPolicy.fits(exact,1,0));
        var half=ReplayAtlasSnapshotPolicy.plan(2048,2048,1,1,true,true,CAP);
        assertTrue(ReplayAtlasSnapshotPolicy.fits(half,16_777_216,1));
        assertFalse(ReplayAtlasSnapshotPolicy.fits(half,16_777_217,1));
        assertFalse(ReplayAtlasSnapshotPolicy.fits(half,0,2));
    }
    @Test void invalidMetadataAndOverflowNeverBecomeSmallAllocation(){
        assertThrows(IllegalArgumentException.class,()->ReplayAtlasSnapshotPolicy.plan(0,2048,1,1,true,true,CAP));
        assertThrows(IllegalArgumentException.class,()->ReplayAtlasSnapshotPolicy.plan(-1,2048,1,1,true,true,CAP));
        assertThrows(IllegalArgumentException.class,()->ReplayAtlasSnapshotPolicy.plan(Integer.MAX_VALUE,Integer.MAX_VALUE,1,1,true,true,CAP));
        assertThrows(IllegalArgumentException.class,()->ReplayAtlasSnapshotPolicy.plan(4096,4096,1,1,true,true,CAP));
        assertThrows(IllegalArgumentException.class,()->ReplayAtlasSnapshotPolicy.plan(16,16,2,1,true,true,CAP));
        assertThrows(IllegalArgumentException.class,()->ReplayAtlasSnapshotPolicy.plan(16,16,1,0,true,true,CAP));
        assertThrows(IllegalArgumentException.class,()->ReplayAtlasSnapshotPolicy.plan(16,16,1,6,true,true,CAP));
        assertThrows(IllegalArgumentException.class,()->ReplayAtlasSnapshotPolicy.plan(16,16,1,1,false,true,CAP));
        assertThrows(IllegalArgumentException.class,()->ReplayAtlasSnapshotPolicy.plan(16,16,1,1,true,false,CAP));
        for(long budget:new long[]{-1,1023,CAP+1})
            assertThrows(IllegalArgumentException.class,()->ReplayAtlasSnapshotPolicy.plan(16,16,1,1,true,true,budget));
    }
    @Test void onlyTheTwoExplicitNativeAtlasResourceIdentitiesAreSelected(){
        assertTrue(ReplayAtlasSnapshotPolicy.selected("minecraft:textures/atlas/blocks.png"));
        assertTrue(ReplayAtlasSnapshotPolicy.selected("minecraft:textures/atlas/items.png"));
        for(String key:new String[]{"minecraft:textures/atlas/armor_trims.png","minecraft:skins/abc","minecraft:textures/entity/player/wide/steve.png","https://example.invalid/blocks.png","Minecraft:textures/atlas/blocks.png"})
            assertFalse(ReplayAtlasSnapshotPolicy.selected(key));
    }
}
