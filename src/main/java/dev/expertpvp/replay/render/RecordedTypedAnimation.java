package dev.expertpvp.replay.render;

import dev.expertpvp.replay.model.EprjModel.*;
import java.util.OptionalLong;

/** Visual DTOs have no own sample stamp. Entity position timestamps are not animation clocks. */
public final class RecordedTypedAnimation {
    private RecordedTypedAnimation(){}
    public static OptionalLong tntRemainingUs(TntVisual visual){return visual.fuseRemainingUs()==null?OptionalLong.empty():OptionalLong.of(visual.fuseRemainingUs());}
    public static float arrowShake(ProjectileVisual visual){return visual.shake()==null?0:Math.max(0,visual.shake());}
    public static double itemAgeTicks(EntityState entity){return entity.fields().ageUs()==null?0:entity.fields().ageUs()/50_000.0;}
    public static double itemSpinRadians(ItemVisual visual){return visual.spinPhase()*Math.PI*2;}
    public static float crystalAgeTicks(EntityState entity,CrystalVisual visual){return visual.rotationPhase()==null?(float)itemAgeTicks(entity):visual.rotationPhase()*120;}
}
