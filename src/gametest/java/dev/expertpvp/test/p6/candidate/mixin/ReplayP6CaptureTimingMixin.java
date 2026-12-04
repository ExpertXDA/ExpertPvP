package dev.expertpvp.test.p6.candidate.mixin;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.expertpvp.replay.capture.platform.ClientCaptureAdapter;
import dev.expertpvp.test.p6.shared.ReplayP6Samples;
import org.spongepowered.asm.mixin.Mixin;
@Mixin(value=ClientCaptureAdapter.class,remap=false)
public abstract class ReplayP6CaptureTimingMixin {
    @WrapMethod(method="runObserverWork") private void p6$observer(Runnable action,Operation<Void> original){int mask=ReplayP6Samples.enter(ReplayP6Samples.MODULE|ReplayP6Samples.RECORDER);try{original.call(action);}finally{ReplayP6Samples.exit(mask);}}
}
