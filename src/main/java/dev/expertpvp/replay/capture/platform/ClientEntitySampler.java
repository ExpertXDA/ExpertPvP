package dev.expertpvp.replay.capture.platform;

import dev.expertpvp.replay.capture.*;
import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.playback.ReplayMath;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.item.*;
import net.minecraft.world.entity.boss.enderdragon.EndCrystal;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.projectile.arrow.*;
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrowableItemProjectile;
import net.minecraft.world.item.ItemStack;
import java.util.*;

/** All Entity/ItemStack references remain in this client-thread object, never in an emitted event. */
final class ClientEntitySampler {
    record Diagnostics(int resident,long sampled,long spawned,long despawned,long rejected,long unsupported,long bootstrapRestarts){}
    private static final net.minecraft.world.entity.EquipmentSlot[] SLOTS={net.minecraft.world.entity.EquipmentSlot.MAINHAND,net.minecraft.world.entity.EquipmentSlot.OFFHAND,
        net.minecraft.world.entity.EquipmentSlot.HEAD,net.minecraft.world.entity.EquipmentSlot.CHEST,net.minecraft.world.entity.EquipmentSlot.LEGS,net.minecraft.world.entity.EquipmentSlot.FEET};
    private static final dev.expertpvp.replay.model.EprjModel.EquipmentSlot[] MODEL_SLOTS={dev.expertpvp.replay.model.EprjModel.EquipmentSlot.MAINHAND,
        dev.expertpvp.replay.model.EprjModel.EquipmentSlot.OFFHAND,dev.expertpvp.replay.model.EprjModel.EquipmentSlot.HEAD,
        dev.expertpvp.replay.model.EprjModel.EquipmentSlot.CHEST,dev.expertpvp.replay.model.EprjModel.EquipmentSlot.LEGS,dev.expertpvp.replay.model.EprjModel.EquipmentSlot.FEET};
    private final ClientCaptureAdapter owner;
    private final EntityAdmission<Entity> admission;
    private final IdentityHashMap<Entity,Track> tracks=new IdentityHashMap<>();
    private final Map<Integer,Entity> networkIds=new HashMap<>();
    private final BoundedDiscovery<Entity> discovery=new BoundedDiscovery<>();
    private final ArrayDeque<Entity> pending=new ArrayDeque<>();
    private final Set<Entity> queued=Collections.newSetFromMap(new IdentityHashMap<>());
    private int roundRobin;
    private Set<UUID> participants=Set.of();
    private long generation,sampled,spawned,despawned,rejected,unsupported;
    private static final class Track {
        final Entity entity;final TrackRef ref;final int typeId;final long epoch;
        EntityFields fields;Map<dev.expertpvp.replay.model.EprjModel.EquipmentSlot,Integer> equipment=Map.of();
        final EnumMap<AnimationChannel,Animation> animations=new EnumMap<>(AnimationChannel.class);
        List<VisualAttachment> visuals=List.of();boolean teleport;long fidelity;
        float ownHealth=Float.NaN,ownMaxHealth=Float.NaN,ownAbsorption=Float.NaN;
        long nativeAnimationTick=-1;
        Track(Entity entity,TrackRef ref,int typeId,long epoch){this.entity=entity;this.ref=ref;this.typeId=typeId;this.epoch=epoch;}
    }
    ClientEntitySampler(ClientCaptureAdapter owner){this.owner=owner;admission=new EntityAdmission<>(owner.settings().entityTracks(),owner.settings().participantReserve());}
    void participants(Set<UUID> uuids){
        if(uuids.size()>16)throw new IllegalArgumentException("Participant cap16");participants=Set.copyOf(uuids);admission.clear();
        for(Track track:new ArrayList<>(tracks.values())){
            Entity entity=track.entity;boolean participant=entity==owner.minecraft().player||entity instanceof Player&&participants.contains(entity.getUUID());
            var decision=admission.offer(entity,new EntityAdmission.Candidate(participant,priority(entity),distance(entity)));
            if(!decision.accepted())remove(entity,Reason.QUOTA_REACHED);else if(decision.evicted()!=null)remove(decision.evicted(),Reason.QUOTA_REACHED);
        }
    }
    Diagnostics diagnostics(){return new Diagnostics(tracks.size(),sampled,spawned,despawned,rejected,unsupported,discovery.restarts());}
    Optional<TrackRef> capturedTrack(UUID uuid){
        if(!owner.active())return Optional.empty();for(Track track:tracks.values())if(track.entity.getUUID().equals(uuid)&&owner.owns(track.entity)&&!track.entity.isRemoved())return Optional.of(track.ref);return Optional.empty();
    }
    Optional<TrackRef> capturedTrack(int networkId){
        if(!owner.active())return Optional.empty();Entity entity=networkIds.get(networkId);Track track=entity==null?null:tracks.get(entity);
        return track!=null&&owner.owns(entity)&&!entity.isRemoved()?Optional.of(track.ref):Optional.empty();
    }
    void reset(){tracks.clear();networkIds.clear();admission.clear();discovery.reset();pending.clear();queued.clear();roundRobin=0;}
    void added(Entity entity){
        if(!owner.active()||!owner.owns(entity)||!owner.inRoi(entity))return;
        if(owner.sink().cooperativeNanosRemaining()>0){observe(entity);return;}
        if(queued.contains(entity))return;
        if(pending.size()>=owner.settings().entityTracks()){rejected++;return;}
        pending.addLast(entity);queued.add(entity);
    }
    void removed(int networkId){
        Entity entity=networkIds.get(networkId);if(entity==null)return;
        if(entity.isRemoved()||owner.minecraft().level==null||owner.minecraft().level.getEntity(networkId)!=entity)remove(entity,Reason.CHUNK_UNLOAD);
    }
    void teleported(int networkId){Entity entity=networkIds.get(networkId);Track track=tracks.get(entity);if(track!=null)track.teleport=true;}
    void tick(){
        if(!owner.active()||owner.minecraft().level==null)return;
        long baselineReserve=owner.sink().cooperativeNanosRemaining()/2;
        Entity self=owner.minecraft().player;if(self!=null)observe(self);
        while(!pending.isEmpty()&&owner.sink().cooperativeNanosRemaining()>baselineReserve){Entity entity=pending.removeFirst();queued.remove(entity);observe(entity);}
        discovery.scan(owner.minecraft().level.entitiesForRendering(),128,()->owner.sink().cooperativeNanosRemaining()>baselineReserve,this::observe);
        // Birth hooks reduce latency; bounded periodic rescans also find existing entities that crossed the ROI.
        List<Track> residents=new ArrayList<>(tracks.values());
        for(Track track:residents){
            if(!owner.active())break;
            if(!owner.owns(track.entity)||track.entity.isRemoved()||!owner.inRoi(track.entity)){remove(track.entity,Reason.SUPERSEDED);continue;}
            if(track.entity==self||track.entity instanceof Player&&participants.contains(track.entity.getUUID())){
                if(track.entity==self||owner.sink().cooperativeNanosRemaining()>baselineReserve)sample(track);
            }
        }
        int count=residents.size(),visited=0,start=count==0?0:Math.floorMod(roundRobin,count);
        while(visited<count&&owner.active()&&owner.sink().cooperativeNanosRemaining()>baselineReserve){
            Track track=residents.get((start+visited++)%count);
            if(tracks.containsKey(track.entity)&&track.entity!=self&&!(track.entity instanceof Player&&participants.contains(track.entity.getUUID())))sample(track);
        }
        roundRobin=count==0?0:(start+Math.max(1,visited))%count;
    }
    private void observe(Entity entity){
        if(!owner.owns(entity)||entity.isRemoved()||!owner.inRoi(entity))return;
        boolean participant=entity==owner.minecraft().player||entity instanceof Player&&participants.contains(entity.getUUID());
        EntityAdmission.Candidate candidate=new EntityAdmission.Candidate(participant,priority(entity),distance(entity));
        var decision=admission.offer(entity,candidate);
        if(!decision.accepted()){rejected++;return;}
        if(decision.evicted()!=null)remove(decision.evicted(),Reason.QUOTA_REACHED);
        if(tracks.containsKey(entity))return;
        Entity old=networkIds.get(entity.getId());if(old!=null&&old!=entity)remove(old,Reason.SUPERSEDED);
        CaptureContext context=owner.sink().context();String key=BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString();String adapter=adapter(entity,key);
        long capabilities=entity instanceof LivingEntity?63:7;
        if(CaptureMappings.projectile(key)!=null||entity instanceof PrimedTnt||entity instanceof EndCrystal||entity instanceof ItemEntity)capabilities|=32;
        int type=owner.sink().entityType(key,adapter,1,capabilities);
        if(type<=0||!owner.active()){admission.remove(entity);return;}
        long id=owner.sink().nextTrackId();if(id<=0||generation==Long.MAX_VALUE){admission.remove(entity);rejected++;return;}
        Track track=new Track(entity,new TrackRef(id,generation++),type,context.epochId());
        EntityFields fields=fields(entity,context);
        if(fields==null){admission.remove(entity);rejected++;return;}
        if(!owner.sink().emit(new EntitySpawn(track.ref,type,context.epochId(),entity.getId(),entity instanceof Player?entity.getUUID():null,fields))){admission.remove(entity);return;}
        track.fields=fields;track.fidelity=fields.fidelityMask()==null?0:fields.fidelityMask();tracks.put(entity,track);networkIds.put(entity.getId(),entity);spawned++;
        selfHealth(track);appearance(track);animations(track);visuals(track);
    }
    private void remove(Entity entity,Reason reason){
        Track track=tracks.remove(entity);admission.remove(entity);networkIds.remove(entity.getId(),entity);
        if(track!=null&&owner.active()){owner.sink().emit(new EntityDespawn(track.ref,reason));despawned++;}
    }
    private void sample(Track track){
        CaptureContext context=owner.sink().context();EntityFields next=fields(track.entity,context);
        if(next==null){remove(track.entity,Reason.ORIGIN_RANGE);return;}
        track.fidelity|=next.fidelityMask()==null?0:next.fidelityMask();
        next=new EntityFields(next.position(),next.rotation(),next.bodyHead(),next.velocity(),next.pose(),next.visibility(),next.bounds(),next.scale(),next.ageUs(),next.appearanceRef(),track.fidelity);
        if(track.teleport){
            var r=next.rotation();var h=next.bodyHead();
            owner.sink().emit(new EntityTeleport(track.ref,new AbsolutePose(track.entity.getX(),track.entity.getY(),track.entity.getZ(),r.yaw(),r.pitch(),h.bodyYaw(),h.headYaw())));track.teleport=false;
        }
        if(!next.equals(track.fields)){owner.sink().emit(new EntitySample(track.ref,next));track.fields=next;}
        selfHealth(track);appearance(track);animations(track);visuals(track);sampled++;
    }
    private void selfHealth(Track track){
        if(!owner.emitStandaloneSelfHealth())return;
        if(track.entity!=owner.minecraft().player||!(track.entity instanceof LivingEntity self))return;
        float health=self.getHealth(),max=self.getMaxHealth(),absorption=self.getAbsorptionAmount();
        if(!Float.isFinite(health)||!Float.isFinite(max)||!Float.isFinite(absorption)||health<0||max<=0||absorption<0)return;
        if(health==track.ownHealth&&max==track.ownMaxHealth&&absorption==track.ownAbsorption)return;
        owner.sink().emit(new CombatEvent(CombatType.SELF_HEALTH,track.ref,null,null,health,max,absorption,null,null,null,null,Provenance.CLIENT_OBSERVED,Quality.OBSERVED,null));
        track.ownHealth=health;track.ownMaxHealth=max;track.ownAbsorption=absorption;
    }
    private EntityFields fields(Entity entity,CaptureContext context){
        double x=entity.getX(),y=entity.getY(),z=entity.getZ();
        Position position;
        try{position=new Position(ReplayMath.quantizePosition(x,context.originX()),ReplayMath.quantizePosition(y,context.originY()),ReplayMath.quantizePosition(z,context.originZ()));}
        catch(IllegalArgumentException ex){return null;}
        float yaw=entity.getYRot(),pitch=entity.getXRot();if(!Float.isFinite(yaw)||!Float.isFinite(pitch))return null;
        long flags=0;
        if(pitch< -90||pitch>90)flags|=Fidelity.BOUNDS_DEGRADED.bit();
        var mapped=CaptureMappings.pose(entity.getPose().name());flags|=mapped.fidelityMask();
        float body=yaw,head=yaw,scale=1;
        if(entity instanceof LivingEntity living){body=living.yBodyRot;head=living.yHeadRot;scale=living.getScale();}
        if(!Float.isFinite(body)||!Float.isFinite(head))return null;
        if(!Float.isFinite(scale)||scale<=0||scale>64){scale=1;flags|=Fidelity.BOUNDS_DEGRADED.bit();}
        if(entity instanceof Player)flags|=Fidelity.MISSING_SKIN.bit();
        String type=BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString();
        String adapter=adapter(entity,type);
        if(adapter.endsWith("fallback")){flags|=Fidelity.UNSUPPORTED_ENTITY_TYPE.bit()|Fidelity.LOSSY_MODEL_ADAPTER.bit();unsupported++;}
        else if(adapter.endsWith("_common"))flags|=Fidelity.LOSSY_MODEL_ADAPTER.bit();
        var box=entity.getBoundingBox();double[] bounds={box.minX-x,box.minY-y,box.minZ-z,box.maxX-x,box.maxY-y,box.maxZ-z};
        boolean valid=true;for(double v:bounds)valid&=Double.isFinite(v)&&Math.abs(v)<=64;
        if(!valid||bounds[3]-bounds[0]>64||bounds[4]-bounds[1]>64||bounds[5]-bounds[2]>64){
            bounds=new double[]{-.3,0,-.3,.3,1.8,.3};flags|=Fidelity.BOUNDS_DEGRADED.bit();
        }
        int visible=(entity.isInvisible()?1:0)|(entity.isDiscrete()?2:0)|(entity.isOnFire()?4:0)|(entity.isCurrentlyGlowing()?8:0);
        Velocity velocity=null;var movement=entity.getDeltaMovement();
        try{velocity=new Velocity(ReplayMath.quantizePosition(movement.x,0),ReplayMath.quantizePosition(movement.y,0),ReplayMath.quantizePosition(movement.z,0));}
        catch(IllegalArgumentException ex){flags|=Fidelity.BOUNDS_DEGRADED.bit();}
        return new EntityFields(position,new Rotation(ReplayMath.yawUnits(yaw),ReplayMath.pitchUnits(Math.clamp(pitch,-90,90))),
            new BodyHead(ReplayMath.yawUnits(body),ReplayMath.yawUnits(head)),velocity,mapped.value(),visible,
            new Bounds((float)bounds[0],(float)bounds[1],(float)bounds[2],(float)bounds[3],(float)bounds[4],(float)bounds[5]),scale,
            Math.max(0,entity instanceof EndCrystal crystal?crystal.time:entity.tickCount)*50_000L,null,flags);
    }
    private void appearance(Track track){
        if(!(track.entity instanceof LivingEntity living))return;
        var next=new EnumMap<dev.expertpvp.replay.model.EprjModel.EquipmentSlot,Integer>(dev.expertpvp.replay.model.EprjModel.EquipmentSlot.class);long flags=0;
        for(int i=0;i<SLOTS.length;i++){
            var copied=EquipmentVisualMapper.copy(living.getItemBySlot(SLOTS[i]),id->owner.minecraft().getResourceManager().getResource(id).isPresent());flags|=copied.fidelityMask();
            int id=copied.descriptor()==null?0:owner.sink().equipment(copied.descriptor());
            if(id>0)next.put(MODEL_SLOTS[i],id);
        }
        if(!next.equals(track.equipment)){owner.sink().emit(new EntityAppearance(track.ref,next));track.equipment=Map.copyOf(next);}
        fidelity(track,flags);
    }
    private void fidelity(Track track,long extra){
        if(extra==0)return;var f=track.fields;long old=f.fidelityMask()==null?0:f.fidelityMask(),next=old|extra;
        if(next==old)return;
        track.fidelity|=extra;
        owner.sink().emit(new EntitySample(track.ref,new EntityFields(null,null,null,null,null,null,null,null,null,null,next)));
        track.fields=new EntityFields(f.position(),f.rotation(),f.bodyHead(),f.velocity(),f.pose(),f.visibility(),f.bounds(),f.scale(),f.ageUs(),f.appearanceRef(),next);
    }
    private void animations(Track track){
        if(!(track.entity instanceof LivingEntity living))return;CaptureContext context=owner.sink().context();long now=context.timeUs();
        var hand=living.swingingArm==null?Hand.NONE:hand(living.swingingArm);
        channel(track,new Animation(AnimationChannel.SWING,now,0,Math.clamp(living.attackAnim,0,1),hand,null,null,null,null));
        float rawWalk=living.walkAnimation.position(),rawSpeed=living.walkAnimation.speed(),walk=normalized(rawWalk);
        channel(track,new Animation(AnimationChannel.WALK,now,0,walk,Hand.NONE,Math.clamp(rawSpeed,0,64),walk,null,null));
        if(track.nativeAnimationTick!=context.clientTickSeq()){
            track.nativeAnimationTick=context.clientTickSeq();
            if(Float.isFinite(rawWalk)&&Math.abs(rawWalk)<=10_000_000&&Float.isFinite(rawSpeed)&&rawSpeed>=0&&rawSpeed<=16)
                owner.sink().emit(new VisualEvent(VisualScope.TRACK,track.ref,null,null,NativeHumanoidAnimationV1.encode(now,context.clientTickSeq(),rawWalk,rawSpeed)));
            else fidelity(track,Fidelity.UNSUPPORTED_ANIMATION.bit());
        }
        channel(track,new Animation(AnimationChannel.HURT,now,0,Math.clamp(1-living.hurtTime/(float)Math.max(1,living.hurtDuration),0,1),Hand.NONE,null,null,null,null));
        channel(track,new Animation(AnimationChannel.DEATH,now,0,Math.clamp(living.deathTime/20f,0,1),Hand.NONE,null,null,null,null));
        ItemStack using=living.getUseItem();if(using.isEmpty()&&living.isUsingItem())using=living.getItemInHand(living.getUsedItemHand());
        var action=CaptureMappings.useAnimation(using.getUseAnimation().name());fidelity(track,action.fidelityMask());
        channel(track,new Animation(AnimationChannel.USE_ITEM,now,0,living.isUsingItem()?0:1,living.isUsingItem()?hand(living.getUsedItemHand()):Hand.NONE,
            null,null,living.isUsingItem()?Math.max(0,living.getUseItemRemainingTicks())*50_000L:0L,action.value()));
    }
    private void channel(Track track,Animation next){
        Animation old=track.animations.get(next.channel());
        if(old!=null&&old.phase()==next.phase()&&old.hand()==next.hand()&&Objects.equals(old.amplitude(),next.amplitude())&&Objects.equals(old.walkPhase(),next.walkPhase())
            &&Objects.equals(old.remainingUseUs(),next.remainingUseUs())&&old.action()==next.action())return;
        owner.sink().emit(new EntityAnimation(track.ref,next));track.animations.put(next.channel(),next);
    }
    private void visuals(Track track){
        Entity entity=track.entity;List<VisualAttachment> result=new ArrayList<>(2);long flags=0;
        if(entity instanceof LivingEntity living)result.add(HumanoidVisualV1.encode(living.getMainArm()==HumanoidArm.LEFT));
        String key=BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString();ProjectileKind kind=CaptureMappings.projectile(key);
        if(kind!=null){
            ItemStack item=entity instanceof AbstractArrow arrow?arrow.getPickupItemStackOrigin():entity instanceof ThrowableItemProjectile thrown?thrown.getItem():ItemStack.EMPTY;
            var descriptor=EquipmentVisualMapper.copy(item,id->owner.minecraft().getResourceManager().getResource(id).isPresent());flags|=descriptor.fidelityMask();
            Integer itemId=descriptor.descriptor()==null?null:owner.sink().equipment(descriptor.descriptor());
            boolean foil=entity instanceof ThrownTrident trident&&trident.isFoil();
            boolean tipped=entity instanceof Arrow arrow&&arrow.getColor()!=-1;
            if(tipped)flags|=Fidelity.UNKNOWN_PROJECTILE_STYLE.bit();
            result.add(new VisualAttachment("expertpvp:projectile",1,new ProjectileVisual(kind,itemId,foil,tipped,entity instanceof AbstractArrow arrow?(float)arrow.shakeTime:null)));
        }else if(entity instanceof PrimedTnt tnt)result.add(new VisualAttachment("expertpvp:tnt",1,new TntVisual(Math.max(0,tnt.getFuse())*50_000L,owner.blockStateId(tnt.getBlockState()))));
        else if(entity instanceof EndCrystal crystal){
            var target=crystal.getBeamTarget();Vector3 beam=target==null?null:new Vector3(target.getX()+.5-entity.getX(),target.getY()+.5-entity.getY(),target.getZ()+.5-entity.getZ());
            if(beam!=null&&(Math.abs(beam.x())>4096||Math.abs(beam.y())>4096||Math.abs(beam.z())>4096)){beam=null;flags|=Fidelity.BOUNDS_DEGRADED.bit();}
            result.add(new VisualAttachment("expertpvp:crystal",1,new CrystalVisual(crystal.showsBottom(),beam,Math.floorMod(crystal.time,120)/120f)));
        }else if(entity instanceof ItemEntity item){
            var descriptor=EquipmentVisualMapper.copy(item.getItem(),id->owner.minecraft().getResourceManager().getResource(id).isPresent());flags|=descriptor.fidelityMask();
            if(descriptor.descriptor()!=null){int id=owner.sink().equipment(descriptor.descriptor());int count=item.getItem().getCount();
                result.add(new VisualAttachment("expertpvp:item",1,new ItemVisual(id,count,copies(count),entity.getId(),item.bobOffs,normalized(ItemEntity.getSpin(item.tickCount,item.bobOffs)))));
                flags|=Fidelity.LOSSY_MODEL_ADAPTER.bit();}
        }
        if(!result.equals(track.visuals)){for(var visual:result)owner.sink().emit(new VisualEvent(VisualScope.TRACK,track.ref,null,null,visual));track.visuals=List.copyOf(result);}
        fidelity(track,flags);
    }
    private int priority(Entity entity){
        if(entity==owner.minecraft().player||entity instanceof Player&&participants.contains(entity.getUUID()))return 0;
        if(entity instanceof Projectile projectile&&projectile.getOwner() instanceof Player)return 1;
        if(entity instanceof Player||entity instanceof Projectile||entity instanceof PrimedTnt||entity instanceof EndCrystal)return 2;
        if(entity instanceof ItemEntity)return 3;return 4;
    }
    private double distance(Entity entity){Entity self=owner.minecraft().player;return self==null?0:entity.distanceToSqr(self);}
    private static String adapter(Entity entity,String key){
        if(entity instanceof Player)return "expertpvp:player";if(CaptureMappings.projectile(key)!=null)return "expertpvp:projectile";
        if(entity instanceof PrimedTnt)return "expertpvp:tnt";if(entity instanceof EndCrystal)return "expertpvp:crystal";if(entity instanceof ItemEntity)return "expertpvp:item";
        if(entity instanceof LivingEntity&&key.startsWith("minecraft:"))return "expertpvp:living_common";
        if(key.startsWith("minecraft:")&&(key.contains("boat")||key.contains("minecart")))return "expertpvp:vehicle_common";
        return "expertpvp:fallback";
    }
    private static Hand hand(InteractionHand hand){return hand==InteractionHand.OFF_HAND?Hand.OFF:Hand.MAIN;}
    private static float normalized(float value){float wrapped=(float)(value/(Math.PI*2)%1);return wrapped<0?wrapped+1:wrapped;}
    private static int copies(int count){return count>48?5:count>32?4:count>16?3:count>1?2:1;}
}
