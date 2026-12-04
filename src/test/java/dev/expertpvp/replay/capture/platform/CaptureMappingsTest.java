package dev.expertpvp.replay.capture.platform;

import dev.expertpvp.replay.model.EprjModel.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CaptureMappingsTest {
    @Test void semanticNamesAreIndependentOfForeignEnumOrdinals(){
        assertEquals(Pose.CROUCHING,CaptureMappings.pose("CROUCHING").value());
        assertEquals(UseAnimation.SPEAR,CaptureMappings.useAnimation("SPEAR").value());
        assertEquals(Fidelity.UNSUPPORTED_POSE.bit(),CaptureMappings.pose("MODDED_POSE").fidelityMask());
        assertEquals(Fidelity.UNSUPPORTED_ANIMATION.bit(),CaptureMappings.useAnimation("UNKNOWN_USE").fidelityMask());
        assertEquals(ProjectileKind.TRIDENT,CaptureMappings.projectile("minecraft:trident"));assertNull(CaptureMappings.projectile("foreign:orb"));
    }
    @Test void optionalHumanoidWireIsFixedAndRejectsReservedFlags(){
        assertTrue(HumanoidVisualV1.decode(HumanoidVisualV1.encode(true)));assertFalse(HumanoidVisualV1.decode(HumanoidVisualV1.encode(false)));
        assertThrows(IllegalArgumentException.class,()->HumanoidVisualV1.decode(new VisualAttachment(HumanoidVisualV1.KEY,1,new OpaqueVisual(new Bytes(new byte[]{1,2})))));
        assertThrows(IllegalArgumentException.class,()->HumanoidVisualV1.decode(new VisualAttachment(HumanoidVisualV1.KEY,1,new OpaqueVisual(new Bytes(new byte[]{2,0})))));
    }
}
