package dev.expertpvp.analytics.platform;

import dev.expertpvp.analytics.AnalyticsModel.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.network.protocol.game.*;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.core.component.DataComponents;
import java.util.*;
import java.util.function.Consumer;

/** Official 1.21.11 read-only boundary. Raw observations have no clock/sequence until the root router stamps them. */
public final class NativeCombatObserver implements AutoCloseable {
    public record Diagnostics(boolean active,long observations,long ownHealthReads,long physicalPresses,long attackDispatches,long swings,String lastError) { }
    private final Minecraft mc;
    private final Consumer<RawObservation> callback;
    private final java.util.function.Supplier<List<dev.expertpvp.duel.lifecycle.LifecycleEvent.Participant>> knownParticipants;
    private final Map<UUID,String> interacted = new LinkedHashMap<>();
    private boolean active,closed,forceOwnSnapshot=true;
    private boolean invalidOwnWindow;
    private Object previousPlayer,previousLevel;
    private Float health,maxHealth,absorption;private Boolean alive;
    private long observations,ownHealthReads,physicalPresses,attackDispatches,swings;
    private String lastError="";
    public NativeCombatObserver(Minecraft minecraft,Consumer<RawObservation> callback){this(minecraft,callback,List::of);}
    public NativeCombatObserver(Minecraft minecraft,Consumer<RawObservation> callback,
                                java.util.function.Supplier<List<dev.expertpvp.duel.lifecycle.LifecycleEvent.Participant>> knownParticipants){
        mc=Objects.requireNonNull(minecraft);this.callback=Objects.requireNonNull(callback);this.knownParticipants=knownParticipants;
    }
    private void owner(){if(!mc.isSameThread())throw new IllegalStateException("Combat observer outside client owner");}
    public void start(){owner();if(active||closed)throw new IllegalStateException("Combat observer already started/closed");CombatObservationHooks.install(this);active=true;}
    public boolean active(){return active&&!closed;}
    private boolean ready(){return active()&&mc.isSameThread()&&mc.player!=null&&mc.level!=null&&!mc.player.isRemoved();}
    public void requestOwnSnapshot(){owner();if(active())forceOwnSnapshot=true;}
    private void emit(Observation data,Quality quality,Provenance provenance,String source){
        if(!active())return;callback.accept(new RawObservation(data,quality,provenance,source));observations++;
    }
    void fail(RuntimeException failure){lastError=failure.getClass().getSimpleName()+": "+failure.getMessage();active=false;closed=true;CombatObservationHooks.uninstall(this);clear();}
    /** Root calls only while a consumer is active. No entities are scanned or stored. */
    public void tick(){
        owner();if(!active())return;if(!ready()){clear();forceOwnSnapshot=true;return;}
        try{
            if(previousPlayer!=mc.player||previousLevel!=mc.level){
                boolean changed=previousPlayer!=null||previousLevel!=null;previousPlayer=mc.player;previousLevel=mc.level;
                health=null;maxHealth=null;absorption=null;alive=null;forceOwnSnapshot=true;
                invalidOwnWindow=false;
                if(changed)emit(new SpatialBoundary(mc.player.getUUID()),Quality.PARTIAL,Provenance.CLIENT_OBSERVED,"minecraft.live_context");
            }
            float h=mc.player.getHealth(),m=mc.player.getMaxHealth(),a=mc.player.getAbsorptionAmount();ownHealthReads++;
            if(!Float.isFinite(h)||!Float.isFinite(m)||!Float.isFinite(a)||h<0||m<=0||a<0){
                if(!invalidOwnWindow){invalidOwnWindow=true;emit(new CoverageGap("Invalid own health sample; life/health unknown"),Quality.PARTIAL,Provenance.CLIENT_OBSERVED,"minecraft.invalid_own_health");}
                forceOwnSnapshot=true;return;
            }
            invalidOwnWindow=false;
            if(forceOwnSnapshot||health==null||h!=health||m!=maxHealth||a!=absorption)emit(new SelfHealth(h,m,a),Quality.OBSERVED,Provenance.CLIENT_OBSERVED,"minecraft.own_health");
            health=h;maxHealth=m;absorption=a;forceOwnSnapshot=false;
            // Official LivingEntity.isAlive is !isRemoved && getHealth()>0; reuse this tick's already observed HP.
            boolean current=!mc.player.isRemoved()&&h>0;if(alive==null||current!=alive)emit(new SelfLife(current,false),Quality.OBSERVED,Provenance.CLIENT_OBSERVED,"minecraft.own_life");alive=current;
        }catch(RuntimeException failure){fail(failure);}
    }
    void mouse(long window,MouseButtonInfo input,int action){
        if(!ready()||action!=1||window!=mc.getWindow().handle()||input.button()!=0&&input.button()!=1)return;
        physicalPresses++;boolean gameplay=mc.screen==null&&mc.getOverlay()==null&&mc.mouseHandler.isMouseGrabbed();
        emit(new PhysicalClick(input.button()==0?Button.LEFT:Button.RIGHT,gameplay),Quality.OBSERVED,Provenance.CLIENT_INPUT,"minecraft.physical_mouse_press");
    }
    void attackDispatch(){
        if(!ready()||mc.screen!=null||mc.getOverlay()!=null||mc.player.isSpectator())return;
        // Official startAttack's ordinary BLOCK branch mines; piercing weapons dispatch before that switch.
        if(mc.hitResult!=null&&mc.hitResult.getType()==HitResult.Type.BLOCK&&!mc.player.getMainHandItem().has(DataComponents.PIERCING_WEAPON))return;
        Entity target=mc.hitResult instanceof EntityHitResult hit?hit.getEntity():null;Double distance=null;
        if(target!=null&&target.level()==mc.level&&!target.isRemoved()){
            double value=mc.player.getBoundingBox().getCenter().distanceTo(target.getBoundingBox().getCenter());if(Double.isFinite(value))distance=value;
        }
        float observedCooldown=mc.player.getAttackStrengthScale(0);Double cooldown=Float.isFinite(observedCooldown)&&observedCooldown>=0&&observedCooldown<=1?(double)observedCooldown:null;
        attackDispatches++;emit(new AttackAttempt(target==null?null:target.getUUID(),cooldown,distance,distance==null?null:DistanceFormula.CENTER_3D,false),Quality.OBSERVED,Provenance.CLIENT_OBSERVED,"minecraft.accepted_start_attack");
    }
    void swing(LocalPlayer player,InteractionHand hand){
        if(!ready()||mc.player!=player)return;swings++;emit(new Swing(hand==InteractionHand.MAIN_HAND?Hand.MAIN:Hand.OFF),Quality.OBSERVED,Provenance.CLIENT_OBSERVED,"minecraft.local_swing_call");
    }
    void damage(ClientboundDamageEventPacket packet){
        if(!ready())return;
        Entity target=mc.level.getEntity(packet.entityId());Entity actor=packet.sourcePosition().isPresent()?null:mc.level.getEntity(packet.sourceCauseId());
        Entity other=target==mc.player?actor:actor==mc.player?target:null;
        if(other instanceof net.minecraft.world.entity.player.Player player && player!=mc.player && interacted.size()<15)
            interacted.putIfAbsent(player.getUUID(),player.getGameProfile().name());
        emit(new DamageObserved(actor==null?null:actor.getUUID(),target==null?null:target.getUUID(),null),Quality.CONFIRMED,Provenance.SERVER_OBSERVED,"minecraft.damage_event_no_amount");
    }
    void critical(ClientboundAnimatePacket packet){
        if(!ready()||packet.getAction()!=ClientboundAnimatePacket.CRITICAL_HIT&&packet.getAction()!=ClientboundAnimatePacket.MAGIC_CRITICAL_HIT)return;
        Entity target=mc.level.getEntity(packet.getId());emit(new CriticalObserved(null,target==null?null:target.getUUID(),false),Quality.OBSERVED,Provenance.SERVER_OBSERVED,"minecraft.critical_animation_no_actor");
    }
    void entityEvent(ClientboundEntityEventPacket packet){
        if(!ready()||packet.getEventId()!=35||packet.getEntity(mc.level)!=mc.player)return;
        emit(new SelfLife(mc.player.isAlive(),true),Quality.CONFIRMED,Provenance.SERVER_OBSERVED,"minecraft.own_totem_event");
    }
    void latency(ClientboundPlayerInfoUpdatePacket packet){
        if(!ready()||!packet.actions().contains(ClientboundPlayerInfoUpdatePacket.Action.UPDATE_LATENCY))return;
        var known=knownParticipants.get();
        var names=new HashMap<>(interacted);
        for(var participant:known) if(participant.displayName()!=null&&participant.displayName().length()<=32)
            names.put(participant.uuid(),participant.displayName());
        int visited=0;for(var entry:packet.entries()){
            if(visited++>=4096)break;
            if(entry.latency()<0)continue;
            if(entry.profileId().equals(mc.player.getUUID()))
                emit(new PingSample(entry.latency()),Quality.OBSERVED,Provenance.SERVER_OBSERVED,"minecraft.own_reported_latency_update");
            else if(names.containsKey(entry.profileId()))
                emit(new ParticipantPing(entry.profileId(),names.get(entry.profileId()),entry.latency()),Quality.OBSERVED,Provenance.SERVER_OBSERVED,"minecraft.participant_latency_update");
        }
    }
    void teleport(int networkId){if(!ready())return;Entity entity=mc.level.getEntity(networkId);if(entity!=null)emit(new SpatialBoundary(entity.getUUID()),Quality.OBSERVED,Provenance.SERVER_OBSERVED,"minecraft.entity_teleport");}
    void ownTeleport(){if(ready())emit(new SpatialBoundary(mc.player.getUUID()),Quality.OBSERVED,Provenance.SERVER_OBSERVED,"minecraft.own_position_correction");}
    public Diagnostics diagnostics(){owner();return new Diagnostics(active(),observations,ownHealthReads,physicalPresses,attackDispatches,swings,lastError);}
    private void clear(){previousPlayer=null;previousLevel=null;health=null;maxHealth=null;absorption=null;alive=null;invalidOwnWindow=false;}
    @Override public void close(){interacted.clear();owner();if(closed)return;active=false;closed=true;CombatObservationHooks.uninstall(this);clear();}
}
