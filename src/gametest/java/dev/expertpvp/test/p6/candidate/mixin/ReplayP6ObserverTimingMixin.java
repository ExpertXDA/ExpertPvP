package dev.expertpvp.test.p6.candidate.mixin;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.expertpvp.analytics.platform.NativeCombatObserver;
import dev.expertpvp.test.p6.candidate.ReplayP6CandidateBridge;
import dev.expertpvp.test.p6.shared.ReplayP6Samples;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.protocol.game.*;
import net.minecraft.world.InteractionHand;
import org.spongepowered.asm.mixin.Mixin;
@Mixin(value=NativeCombatObserver.class,remap=false)
public abstract class ReplayP6ObserverTimingMixin {
    private static int p6$enter(){return ReplayP6Samples.enter(ReplayP6CandidateBridge.mask()|ReplayP6Samples.OBSERVER_SCOPE);}
    @WrapMethod(method="tick") private void p6$tick(Operation<Void> original){int m=p6$enter();try{original.call();}finally{ReplayP6Samples.exit(m);}}
    @WrapMethod(method="mouse") private void p6$mouse(long window,MouseButtonInfo input,int action,Operation<Void> original){int m=p6$enter();try{original.call(window,input,action);}finally{ReplayP6Samples.exit(m);}}
    @WrapMethod(method="attackDispatch") private void p6$attack(Operation<Void> original){int m=p6$enter();try{original.call();}finally{ReplayP6Samples.exit(m);}}
    @WrapMethod(method="swing") private void p6$swing(LocalPlayer player,InteractionHand hand,Operation<Void> original){int m=p6$enter();try{original.call(player,hand);}finally{ReplayP6Samples.exit(m);}}
    @WrapMethod(method="damage") private void p6$damage(ClientboundDamageEventPacket value,Operation<Void> original){int m=p6$enter();try{original.call(value);}finally{ReplayP6Samples.exit(m);}}
    @WrapMethod(method="critical") private void p6$critical(ClientboundAnimatePacket value,Operation<Void> original){int m=p6$enter();try{original.call(value);}finally{ReplayP6Samples.exit(m);}}
    @WrapMethod(method="entityEvent") private void p6$entity(ClientboundEntityEventPacket value,Operation<Void> original){int m=p6$enter();try{original.call(value);}finally{ReplayP6Samples.exit(m);}}
    @WrapMethod(method="latency") private void p6$latency(ClientboundPlayerInfoUpdatePacket value,Operation<Void> original){int m=p6$enter();try{original.call(value);}finally{ReplayP6Samples.exit(m);}}
    @WrapMethod(method="teleport") private void p6$teleport(int value,Operation<Void> original){int m=p6$enter();try{original.call(value);}finally{ReplayP6Samples.exit(m);}}
    @WrapMethod(method="ownTeleport") private void p6$ownTeleport(Operation<Void> original){int m=p6$enter();try{original.call();}finally{ReplayP6Samples.exit(m);}}
}
