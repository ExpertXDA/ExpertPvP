package dev.expertpvp.test.p6.candidate.mixin;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.expertpvp.analytics.platform.CombatObservationHooks;
import dev.expertpvp.test.p6.candidate.ReplayP6CandidateBridge;
import dev.expertpvp.test.p6.shared.ReplayP6Samples;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.protocol.game.*;
import net.minecraft.world.InteractionHand;
import org.spongepowered.asm.mixin.Mixin;
@Mixin(value=CombatObservationHooks.class,remap=false)
public abstract class ReplayP6CombatRouterTimingMixin {
    private static int p6$enter(){return ReplayP6Samples.enter(ReplayP6CandidateBridge.mask()|ReplayP6Samples.OBSERVER_SCOPE);}
    @WrapMethod(method="active") private static boolean p6$active(Operation<Boolean> original){int m=p6$enter();try{return original.call();}finally{ReplayP6Samples.exit(m);}}
    @WrapMethod(method="mouse") private static void p6$mouse(long window,MouseButtonInfo input,int action,Operation<Void> original){int m=p6$enter();try{original.call(window,input,action);}finally{ReplayP6Samples.exit(m);}}
    @WrapMethod(method={"attackDispatch","ownTeleport"}) private static void p6$empty(Operation<Void> original){int m=p6$enter();try{original.call();}finally{ReplayP6Samples.exit(m);}}
    @WrapMethod(method="swing") private static void p6$swing(LocalPlayer player,InteractionHand hand,Operation<Void> original){int m=p6$enter();try{original.call(player,hand);}finally{ReplayP6Samples.exit(m);}}
    @WrapMethod(method="damage") private static void p6$damage(ClientboundDamageEventPacket packet,Operation<Void> original){int m=p6$enter();try{original.call(packet);}finally{ReplayP6Samples.exit(m);}}
    @WrapMethod(method="critical") private static void p6$critical(ClientboundAnimatePacket packet,Operation<Void> original){int m=p6$enter();try{original.call(packet);}finally{ReplayP6Samples.exit(m);}}
    @WrapMethod(method="entityEvent") private static void p6$event(ClientboundEntityEventPacket packet,Operation<Void> original){int m=p6$enter();try{original.call(packet);}finally{ReplayP6Samples.exit(m);}}
    @WrapMethod(method="latency") private static void p6$latency(ClientboundPlayerInfoUpdatePacket packet,Operation<Void> original){int m=p6$enter();try{original.call(packet);}finally{ReplayP6Samples.exit(m);}}
    @WrapMethod(method="teleport") private static void p6$teleport(int id,Operation<Void> original){int m=p6$enter();try{original.call(id);}finally{ReplayP6Samples.exit(m);}}
}
