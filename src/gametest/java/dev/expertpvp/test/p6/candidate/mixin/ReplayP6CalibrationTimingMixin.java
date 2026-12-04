package dev.expertpvp.test.p6.candidate.mixin;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.expertpvp.test.p6.candidate.ReplayP6CandidateBridge;
import dev.expertpvp.test.p6.shared.ReplayP6Samples;
import org.spongepowered.asm.mixin.Mixin;
/** Real wrapper/trampoline calibration, not an estimate from a different timer API. */
@Mixin(value=ReplayP6CandidateBridge.class,remap=false)
public abstract class ReplayP6CalibrationTimingMixin {
    @WrapMethod(method="calibration0") private static void p6$zero(Operation<Void> original){int mask=ReplayP6Samples.enter(ReplayP6Samples.MODULE|ReplayP6Samples.RECORDER|ReplayP6Samples.OBSERVER_SCOPE);try{original.call();}finally{ReplayP6Samples.exit(mask);}}
    @WrapMethod(method="calibration6") private static void p6$six(long a,long b,int c,int d,Object e,Object f,Operation<Void> original){int mask=ReplayP6Samples.enter(ReplayP6Samples.MODULE|ReplayP6Samples.RECORDER|ReplayP6Samples.OBSERVER_SCOPE);try{original.call(a,b,c,d,e,f);}finally{ReplayP6Samples.exit(mask);}}
}
