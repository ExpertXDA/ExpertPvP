package dev.expertpvp.test;

import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.boss.enderdragon.EndCrystal;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;

import java.util.*;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Native integrated-server fixtures, authored by the capture implementer.
 * These execution facts are inputs to the independent EPRJ/PNG oracle, never acceptance results.
 * Live server objects are private and are touched only inside an owning server callback.
 */
public final class ReplayP2EntityDriver {
    private static final int FIRST_REMOTE_ID=600_000;
    private ReplayP2EntityDriver() { }

    public record Fixtures(List<UUID> remoteUuids,List<Integer> remoteIds,List<UUID> entityUuids,
                           List<Integer> entityIds,List<String> entityTypes,UUID unsupportedUuid,ServerHandles handles) {
        public Fixtures {
            remoteUuids=List.copyOf(remoteUuids);remoteIds=List.copyOf(remoteIds);
            entityUuids=List.copyOf(entityUuids);entityIds=List.copyOf(entityIds);entityTypes=List.copyOf(entityTypes);
            Objects.requireNonNull(unsupportedUuid);Objects.requireNonNull(handles);
        }
    }

    /** Opaque to client/test consumers: no public access to a live entity or connection. */
    public static final class ServerHandles {
        private final MinecraftServer server;
        private final List<ReplayP2ServerFixtures.Remote> remotes=new ArrayList<>();
        private final List<Entity> entities=new ArrayList<>();
        private ReplayP2ServerFixtures.Remote replacement;
        private boolean originalRemoved,disposed;
        private ServerHandles(MinecraftServer server){this.server=server;}
        private void check(){if(!server.isSameThread()||!server.isSingleplayer())throw new IllegalStateException("Owning controlled server thread required");}
    }

    public static Fixtures prepare(ClientGameTestContext ctx,TestSingleplayerContext world) {
        Fixtures fixtures=world.getServer().computeOnServer(server->{
            ServerPlayer recipient=server.getPlayerList().getPlayers().getFirst();
            ServerHandles handles=new ServerHandles(server);handles.check();
            List<UUID> remoteUuids=new ArrayList<>(),entityUuids=new ArrayList<>();
            List<Integer> remoteIds=new ArrayList<>(),entityIds=new ArrayList<>();List<String> entityTypes=new ArrayList<>();
            for(int index=0;index<40;index++){
                double x=index==0?-19:index==1?-15:-22+(index-2)%11;
                double z=index<2?-16:-23+(index-2)/11*2;
                var remote=ReplayP2ServerFixtures.remote(server,recipient,FIRST_REMOTE_ID+index,index,x,70,z,
                        index==0?60:index==1?205:0,index==0?120:index==1?155:0);
                handles.remotes.add(remote);remoteUuids.add(remote.uuid());remoteIds.add(remote.id());
            }
            check(ReplayP2FixtureMod.unsupported!=null,"Test-only unsupported EntityType was not registered before registry freeze");
            List<EntityType<?>> types=List.of(EntityType.ARROW,EntityType.SPECTRAL_ARROW,EntityType.TRIDENT,
                    EntityType.ENDER_PEARL,EntityType.SNOWBALL,EntityType.EGG,EntityType.FIREBALL,
                    EntityType.SMALL_FIREBALL,EntityType.DRAGON_FIREBALL,EntityType.TNT,EntityType.END_CRYSTAL,
                    EntityType.ITEM,ReplayP2FixtureMod.unsupported,EntityType.ARMOR_STAND,EntityType.MINECART,EntityType.OAK_BOAT);
            UUID unsupported=null;
            for(int index=0;index<types.size();index++){
                EntityType<?> type=types.get(index);Entity entity=type.create(recipient.level(),EntitySpawnReason.COMMAND);
                check(entity!=null,"Native fixture type disabled: "+BuiltInRegistries.ENTITY_TYPE.getKey(type));
                entity.setPos(-23+(index%8)*1.5,72+(index/8)*2,-26+(index/8)*2);
                entity.setYRot(17*index);entity.setXRot(-12+index);entity.setNoGravity(true);
                entity.setDeltaMovement(Vec3.ZERO);entity.setInvulnerable(true);
                if(entity instanceof Mob mob){mob.setNoAi(true);mob.setPersistenceRequired();}
                if(entity instanceof PrimedTnt tnt)tnt.setFuse(24_000);
                if(entity instanceof EndCrystal crystal){crystal.setShowBottom(false);crystal.setBeamTarget(new BlockPos(-18,78,-24));}
                if(entity instanceof ItemEntity item)item.setItem(ReplayP2ServerFixtures.customSword(false));
                check(recipient.level().addFreshEntity(entity),"Native addFreshEntity rejected "+BuiltInRegistries.ENTITY_TYPE.getKey(type));
                handles.entities.add(entity);entityUuids.add(entity.getUUID());entityIds.add(entity.getId());
                entityTypes.add(BuiltInRegistries.ENTITY_TYPE.getKey(type).toString());
                if(type==ReplayP2FixtureMod.unsupported)unsupported=entity.getUUID();
            }
            return new Fixtures(remoteUuids,remoteIds,entityUuids,entityIds,entityTypes,unsupported,handles);
        });
        ctx.waitFor(mc->{
            if(mc.level==null)return false;
            for(int index=0;index<fixtures.remoteIds().size();index++){
                Entity entity=mc.level.getEntity(fixtures.remoteIds().get(index));
                if(entity==null||!entity.getUUID().equals(fixtures.remoteUuids().get(index)))return false;
            }
            for(int index=0;index<fixtures.entityIds().size();index++){
                Entity entity=mc.level.getEntity(fixtures.entityIds().get(index));
                if(entity==null||!entity.getUUID().equals(fixtures.entityUuids().get(index)))return false;
            }
            return true;
        },400);
        return fixtures;
    }

    public static Map<String,Object> mutate(ClientGameTestContext ctx,TestSingleplayerContext world,
                                             ReplayP2Runtime.Session session,Fixtures fixtures) {
        Map<String,Object> facts=new LinkedHashMap<>();
        facts.put("provenance","Capture-author native fixture driver; independent QA owns journal and visual verdicts");
        facts.put("remoteCount",fixtures.remoteIds().size());facts.put("nativeEntityTypes",fixtures.entityTypes());
        facts.put("foregroundUuids",fixtures.remoteUuids().subList(0,2).stream().map(UUID::toString).toList());
        facts.put("unsupportedUuid",fixtures.unsupportedUuid().toString());
        // A count is only a sampling grace condition; independent QA still checks each native actor by identity/type.
        ctx.waitFor(mc->session.adapter.diagnostics().entityResident()>=57,500);
        grace(ctx,20);observe(ctx,session,"entity-baseline");

        server(world,fixtures,handles->{
            var recipient=recipient(handles);var a=handles.remotes.getFirst();var b=handles.remotes.get(1);
            ReplayP2ServerFixtures.equipment(recipient,a,new ItemStack(Items.DIAMOND_SWORD),new ItemStack(Items.SHIELD));
            ReplayP2ServerFixtures.equipment(recipient,b,new ItemStack(Items.GOLDEN_AXE),new ItemStack(Items.TOTEM_OF_UNDYING));
            ReplayP2ServerFixtures.rotation(recipient,b,205,-18,155);
        });
        waitActor(ctx,fixtures,entity->entity.getMainHandItem().is(Items.DIAMOND_SWORD)&&entity.getOffhandItem().is(Items.SHIELD));
        grace(ctx,3);observe(ctx,session,"entity-equipment");
        server(world,fixtures,handles->ReplayP2ServerFixtures.swing(recipient(handles),handles.remotes.getFirst(),false));
        waitActor(ctx,fixtures,entity->entity.swinging&&entity.swingingArm==InteractionHand.MAIN_HAND&&entity.attackAnim>0);
        facts.put("mainSwingNative",swingTruth(ctx,fixtures));observe(ctx,session,"entity-main-swing");
        grace(ctx,8);

        server(world,fixtures,handles->ReplayP2ServerFixtures.equipment(recipient(handles),handles.remotes.getFirst(),new ItemStack(Items.SHIELD),new ItemStack(Items.DIAMOND_SWORD)));
        waitActor(ctx,fixtures,entity->entity.getMainHandItem().is(Items.SHIELD)&&entity.getOffhandItem().is(Items.DIAMOND_SWORD));
        grace(ctx,3);observe(ctx,session,"entity-equipment-swapped");
        server(world,fixtures,handles->ReplayP2ServerFixtures.swing(recipient(handles),handles.remotes.getFirst(),true));
        waitActor(ctx,fixtures,entity->entity.swinging&&entity.swingingArm==InteractionHand.OFF_HAND&&entity.attackAnim>0);
        facts.put("offSwingNative",swingTruth(ctx,fixtures));observe(ctx,session,"entity-off-swing");
        grace(ctx,8);

        pose(ctx,world,session,fixtures,Pose.CROUCHING,"entity-crouching");
        pose(ctx,world,session,fixtures,Pose.SWIMMING,"entity-swimming");
        pose(ctx,world,session,fixtures,Pose.FALL_FLYING,"entity-fall-flying");
        pose(ctx,world,session,fixtures,Pose.STANDING,"entity-standing");

        server(world,fixtures,handles->{
            var source=handles.remotes.getFirst().source();ClientInformation old=source.clientInformation();
            source.updateOptions(new ClientInformation(old.language(),old.viewDistance(),old.chatVisibility(),old.chatColors(),
                    old.modelCustomisation(),HumanoidArm.LEFT,old.textFilteringEnabled(),old.allowsListing(),old.particleStatus()));
            ReplayP2ServerFixtures.metadata(recipient(handles),source);
        });
        waitActor(ctx,fixtures,entity->entity.getMainArm()==HumanoidArm.LEFT);
        grace(ctx,3);observe(ctx,session,"entity-left-handed");

        server(world,fixtures,handles->ReplayP2ServerFixtures.rotation(recipient(handles),handles.remotes.getFirst(),359,12,35));
        waitActor(ctx,fixtures,entity->Math.abs(Mth.wrapDegrees(entity.getYRot()-Mth.unpackDegrees(Mth.packDegrees(359))))<.01f);
        grace(ctx,3);observe(ctx,session,"entity-yaw-before");
        server(world,fixtures,handles->ReplayP2ServerFixtures.rotation(recipient(handles),handles.remotes.getFirst(),1,12,40));
        waitActor(ctx,fixtures,entity->Math.abs(Mth.wrapDegrees(entity.getYRot()-Mth.unpackDegrees(Mth.packDegrees(1))))<.01f);
        grace(ctx,3);observe(ctx,session,"entity-yaw-after");
        facts.put("yawPacketsDegrees",List.of(359,1));
        facts.put("yawNativeQuantizedDegrees",List.of(Mth.unpackDegrees(Mth.packDegrees(359)),Mth.unpackDegrees(Mth.packDegrees(1))));

        server(world,fixtures,handles->ReplayP2ServerFixtures.equipment(recipient(handles),handles.remotes.getFirst(),ReplayP2ServerFixtures.customSword(false),new ItemStack(Items.SHIELD)));
        waitActor(ctx,fixtures,entity->Boolean.TRUE.equals(entity.getMainHandItem().get(DataComponents.ENCHANTMENT_GLINT_OVERRIDE))
                &&entity.getMainHandItem().has(DataComponents.CUSTOM_MODEL_DATA));
        grace(ctx,3);observe(ctx,session,"entity-custom-model");
        facts.put("customModelNative",ctx.computeOnClient(mc->{
            ItemStack stack=actor(mc,fixtures).getMainHandItem();var custom=stack.get(DataComponents.CUSTOM_MODEL_DATA);
            return Map.<String,Object>of("glintOverride",Boolean.TRUE.equals(stack.get(DataComponents.ENCHANTMENT_GLINT_OVERRIDE)),
                    "floats",List.copyOf(custom.floats()),"flags",List.copyOf(custom.flags()),"strings",List.copyOf(custom.strings()),"colors",List.copyOf(custom.colors()));
        }));
        server(world,fixtures,handles->ReplayP2ServerFixtures.equipment(recipient(handles),handles.remotes.getFirst(),ReplayP2ServerFixtures.customSword(true),new ItemStack(Items.SHIELD)));
        waitActor(ctx,fixtures,entity->{var model=entity.getMainHandItem().get(DataComponents.ITEM_MODEL);return model!=null&&model.toString().equals("expertpvp_test:missing_p2_model");});
        grace(ctx,3);observe(ctx,session,"entity-missing-model");
        facts.put("missingModelNative",ctx.computeOnClient(mc->actor(mc,fixtures).getMainHandItem().get(DataComponents.ITEM_MODEL).toString()));

        server(world,fixtures,handles->{var source=handles.remotes.getFirst().source();source.startUsingItem(InteractionHand.OFF_HAND);ReplayP2ServerFixtures.metadata(recipient(handles),source);});
        waitActor(ctx,fixtures,entity->entity.isUsingItem()&&entity.getUsedItemHand()==InteractionHand.OFF_HAND);
        grace(ctx,3);observe(ctx,session,"entity-use-item");
        server(world,fixtures,handles->{var source=handles.remotes.getFirst().source();source.stopUsingItem();ReplayP2ServerFixtures.metadata(recipient(handles),source);});

        server(world,fixtures,handles->{
            var remote=handles.remotes.getFirst();
            ReplayP2ServerFixtures.equipment(recipient(handles),remote,remote.source().getMainHandItem(),ItemStack.EMPTY);
        });
        waitActor(ctx,fixtures,entity->entity.getMainHandItem().is(Items.DIAMOND_SWORD)&&entity.getOffhandItem().isEmpty());
        grace(ctx,3);observe(ctx,session,"entity-offhand-cleared");
        facts.put("offhandClearedNative",ctx.computeOnClient(mc->actor(mc,fixtures).getOffhandItem().isEmpty()));

        double x=-19.123456,y=70.234567,z=-16.345678;
        server(world,fixtures,handles->ReplayP2ServerFixtures.teleport(recipient(handles),handles.remotes.getFirst(),x,y,z,47,-13));
        waitActor(ctx,fixtures,entity->Math.abs(entity.getX()-x)<1e-8&&Math.abs(entity.getY()-y)<1e-8&&Math.abs(entity.getZ()-z)<1e-8);
        grace(ctx,3);observe(ctx,session,"entity-teleport");facts.put("teleportNativeDestination",List.of(x,y,z));

        server(world,fixtures,handles->{ReplayP2ServerFixtures.remove(recipient(handles),handles.remotes.getFirst());handles.originalRemoved=true;});
        ctx.waitFor(mc->mc.level!=null&&mc.level.getEntity(fixtures.remoteIds().getFirst())==null,200);
        grace(ctx,3);observe(ctx,session,"entity-despawn");
        UUID replacementUuid=world.getServer().computeOnServer(server->{
            var handles=fixtures.handles();handles.check();
            handles.replacement=ReplayP2ServerFixtures.remote(server,recipient(handles),fixtures.remoteIds().getFirst(),1000,-19,70,-16,35,80);
            return handles.replacement.uuid();
        });
        ctx.waitFor(mc->{Entity entity=mc.level==null?null:mc.level.getEntity(fixtures.remoteIds().getFirst());return entity!=null&&entity.getUUID().equals(replacementUuid);},200);
        grace(ctx,12);observe(ctx,session,"entity-id-reused");
        facts.put("networkIdReuse",Map.of("id",fixtures.remoteIds().getFirst(),"oldUuid",fixtures.remoteUuids().getFirst().toString(),"newUuid",replacementUuid.toString()));
        facts.put("originOverflowScope","The main independent test owns actual self-origin range relocation; a remote actor outside ROI is not an origin-overflow assertion");
        return Collections.unmodifiableMap(facts);
    }

    public static void dispose(ClientGameTestContext ctx,TestSingleplayerContext world,Fixtures fixtures) {
        server(world,fixtures,handles->{
            if(handles.disposed)return;handles.disposed=true;var recipient=recipient(handles);
            for(int index=0;index<handles.remotes.size();index++)if(index!=0||!handles.originalRemoved)ReplayP2ServerFixtures.remove(recipient,handles.remotes.get(index));
            if(handles.replacement!=null)ReplayP2ServerFixtures.remove(recipient,handles.replacement);
            for(Entity entity:handles.entities)entity.discard();
            handles.remotes.clear();handles.entities.clear();handles.replacement=null;
        });
    }

    private static void server(TestSingleplayerContext world,Fixtures fixtures,Consumer<ServerHandles> action){
        world.getServer().runOnServer(server->{var handles=fixtures.handles();handles.check();action.accept(handles);});
    }
    private static ServerPlayer recipient(ServerHandles handles){handles.check();return handles.server.getPlayerList().getPlayers().getFirst();}
    private static LivingEntity actor(Minecraft mc,Fixtures fixtures){
        Entity entity=mc.level==null?null:mc.level.getEntity(fixtures.remoteIds().getFirst());
        if(!(entity instanceof LivingEntity living)||!entity.getUUID().equals(fixtures.remoteUuids().getFirst()))throw new AssertionError("Original foreground actor is not present on client");
        return living;
    }
    private static void waitActor(ClientGameTestContext ctx,Fixtures fixtures,Predicate<LivingEntity> predicate){
        ctx.waitFor(mc->{Entity entity=mc.level==null?null:mc.level.getEntity(fixtures.remoteIds().getFirst());return entity instanceof LivingEntity living
                &&entity.getUUID().equals(fixtures.remoteUuids().getFirst())&&predicate.test(living);},200);
    }
    private static void pose(ClientGameTestContext ctx,TestSingleplayerContext world,ReplayP2Runtime.Session session,Fixtures fixtures,Pose pose,String label){
        server(world,fixtures,handles->ReplayP2ServerFixtures.pose(recipient(handles),handles.remotes.getFirst(),pose));
        waitActor(ctx,fixtures,entity->entity.getPose()==pose);grace(ctx,3);observe(ctx,session,label);
    }
    private static Map<String,Object> swingTruth(ClientGameTestContext ctx,Fixtures fixtures){
        return ctx.computeOnClient(mc->{var living=actor(mc,fixtures);return Map.<String,Object>of("hand",living.swingingArm.name(),"phase",living.attackAnim,"swinging",living.swinging);});
    }
    private static void observe(ClientGameTestContext ctx,ReplayP2Runtime.Session session,String label){
        ctx.runOnClient(mc->session.observeNextTick(label));ctx.waitFor(mc->session.observed(label),200);
        String failure=ctx.computeOnClient(mc->session.failure);check(failure.isBlank(),"Capture runtime failed before "+label+": "+failure);
    }
    private static void grace(ClientGameTestContext ctx,int ticks){
        long start=ctx.computeOnClient(mc->mc.level==null?0L:mc.level.getGameTime());
        ctx.waitFor(mc->mc.level!=null&&mc.level.getGameTime()>=start+ticks,Math.max(200,ticks*4));
    }
    private static void check(boolean condition,String reason){if(!condition)throw new AssertionError(reason);}
}
