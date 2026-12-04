package dev.expertpvp.test.p6.candidate.mixin;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.expertpvp.analytics.AnalyticsModel;
import dev.expertpvp.duel.lifecycle.LifecycleEvent;
import dev.expertpvp.modules.ReplayObservationTranslator;
import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.test.p6.shared.ReplayP6Samples;
import org.spongepowered.asm.mixin.Mixin;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
@Mixin(value=ReplayObservationTranslator.class,remap=false)
public abstract class ReplayP6TranslatorTimingMixin {
    @WrapMethod(method="observation") private static Optional<Event> p6$observation(AnalyticsModel.ObservedEvent value,UUID self,Function<UUID,TrackRef> tracks,long epoch,Operation<Optional<Event>> original){int mask=ReplayP6Samples.enter(ReplayP6Samples.MODULE|ReplayP6Samples.RECORDER|ReplayP6Samples.TRANSLATOR);try{return original.call(value,self,tracks,epoch);}finally{ReplayP6Samples.exit(mask);}}
    @WrapMethod(method="boundary") private static MatchRoundEvent p6$boundary(LifecycleEvent value,Long epoch,Operation<MatchRoundEvent> original){int mask=ReplayP6Samples.enter(ReplayP6Samples.MODULE|ReplayP6Samples.RECORDER|ReplayP6Samples.TRANSLATOR);try{return original.call(value,epoch);}finally{ReplayP6Samples.exit(mask);}}
}
