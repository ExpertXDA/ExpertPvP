package dev.expertpvp.analytics.platform;

import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.protocol.game.*;
import net.minecraft.world.InteractionHand;

/** OFF is a nullable-router branch before callbacks, live reads or owned allocations. No original game operation is wrapped. */
public final class CombatObservationHooks {
    private static volatile NativeCombatObserver active;
    private CombatObservationHooks(){}
    static void install(NativeCombatObserver observer){if(active!=null&&active!=observer)throw new IllegalStateException("Another raw combat observer is active");active=observer;}
    static void uninstall(NativeCombatObserver observer){if(active==observer)active=null;}
    public static boolean active(){return active!=null;}
    public static void mouse(long window,MouseButtonInfo input,int action){var observer=active;if(observer==null)return;try{observer.mouse(window,input,action);}catch(RuntimeException failure){observer.fail(failure);}}
    public static void attackDispatch(){var observer=active;if(observer==null)return;try{observer.attackDispatch();}catch(RuntimeException failure){observer.fail(failure);}}
    public static void swing(LocalPlayer player,InteractionHand hand){var observer=active;if(observer==null)return;try{observer.swing(player,hand);}catch(RuntimeException failure){observer.fail(failure);}}
    public static void damage(ClientboundDamageEventPacket packet){var observer=active;if(observer==null)return;try{observer.damage(packet);}catch(RuntimeException failure){observer.fail(failure);}}
    public static void critical(ClientboundAnimatePacket packet){var observer=active;if(observer==null)return;try{observer.critical(packet);}catch(RuntimeException failure){observer.fail(failure);}}
    public static void entityEvent(ClientboundEntityEventPacket packet){var observer=active;if(observer==null)return;try{observer.entityEvent(packet);}catch(RuntimeException failure){observer.fail(failure);}}
    public static void latency(ClientboundPlayerInfoUpdatePacket packet){var observer=active;if(observer==null)return;try{observer.latency(packet);}catch(RuntimeException failure){observer.fail(failure);}}
    public static void teleport(int networkId){var observer=active;if(observer==null)return;try{observer.teleport(networkId);}catch(RuntimeException failure){observer.fail(failure);}}
    public static void ownTeleport(){var observer=active;if(observer==null)return;try{observer.ownTeleport();}catch(RuntimeException failure){observer.fail(failure);}}
}
