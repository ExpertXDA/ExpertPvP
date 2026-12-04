package dev.expertpvp.test.p6.candidate.mixin;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.expertpvp.analytics.AnalyticsModel.RawObservation;
import dev.expertpvp.duel.lifecycle.LifecycleEvent;
import dev.expertpvp.modules.MatchModuleCoordinator;
import dev.expertpvp.modules.ModuleSettings;
import dev.expertpvp.test.p6.candidate.ReplayP6CandidateBridge;
import dev.expertpvp.test.p6.shared.ReplayP6Samples;
import org.spongepowered.asm.mixin.Mixin;
@Mixin(value=MatchModuleCoordinator.class,remap=false)
public abstract class ReplayP6ModuleTimingMixin {
    @WrapMethod(method="beginTick") private void p6$begin(long seq,Operation<Void> original){ReplayP6Samples.sequence(seq);int mask=ReplayP6Samples.enter(ReplayP6CandidateBridge.mask());try{original.call(seq);}finally{ReplayP6Samples.exit(mask);}}
    @WrapMethod(method="endTick") private void p6$end(Operation<Void> original){int mask=ReplayP6Samples.enter(ReplayP6CandidateBridge.mask());try{original.call();}finally{ReplayP6Samples.exit(mask);}}
    @WrapMethod(method="observe") private void p6$observe(RawObservation value,Operation<Void> original){int mask=ReplayP6Samples.enter(ReplayP6CandidateBridge.mask());try{original.call(value);}finally{ReplayP6Samples.exit(mask);}}
    @WrapMethod(method="onLifecycle") private void p6$lifecycle(LifecycleEvent value,Operation<Void> original){int mask=ReplayP6Samples.enter(ReplayP6CandidateBridge.mask());try{original.call(value);}finally{ReplayP6Samples.exit(mask);}}
    @WrapMethod(method="poll") private void p6$poll(Operation<Void> original){int mask=ReplayP6Samples.enter(ReplayP6CandidateBridge.mask());try{original.call();}finally{ReplayP6Samples.exit(mask);}}
    @WrapMethod(method="applySettings") private void p6$settings(ModuleSettings value,Operation<Void> original){int mask=ReplayP6Samples.enter(ReplayP6CandidateBridge.mask());try{original.call(value);}finally{ReplayP6Samples.exit(mask);}}
}
