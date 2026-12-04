package dev.expertpvp.replay.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.capture.platform.NativeHumanoidAnimationV1;
import dev.expertpvp.replay.playback.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.model.object.equipment.ShieldModel;
import net.minecraft.client.model.object.projectile.TridentModel;
import net.minecraft.client.model.player.PlayerModel;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.block.model.ItemTransform;
import net.minecraft.client.renderer.entity.ArmorModelSet;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.special.SpecialModelRenderer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.DefaultPlayerSkin;
import net.minecraft.client.resources.model.EquipmentClientInfo;
import net.minecraft.client.resources.model.ModelBakery;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.player.PlayerModelType;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomModelData;
import net.minecraft.world.item.component.DyedItemColor;
import net.minecraft.world.item.equipment.EquipmentAsset;

import java.util.*;
import java.util.function.Function;

/** Native owned model trees and immediate copied item quads. Never owns a live entity/world or a deferred submit node. */
public final class NativeReplayActors implements AutoCloseable {
    public record CachedSkin(String textureKey, boolean slim) {
        public CachedSkin {
            new ReplayMaterial(textureKey, ReplayMaterial.Layer.CUTOUT);
            if (textureKey.contains("://") || textureKey.substring(textureKey.indexOf(':') + 1).startsWith("/"))
                throw new IllegalArgumentException("Cached skin requires a local resource identity, never a URL or absolute path");
        }
    }
    public record Diagnostics(int nativePlayers, int nativeArmorLayers, int itemQuads, int nativeSpecialModels,
                              int actorBudgetSkipped, int cooperativeOverruns, boolean closed) { }
    /** Pure state mapping is public so literal independent fixtures can check hands/phase without a game renderer. */
    public record AnimationState(float swingPhase, Hand swingHand, float walkPosition, float walkSpeed,
                                 UseAnimation use, Hand useHand, float useTicks, float deathTicks, boolean approximateWalk) { }
    private static final int MAX_ACTORS = 256, MAX_ITEM_LAYERS = 32, MAX_ITEM_QUADS = 2048;
    private Map<UUID, CachedSkin> skins;
    private Function<ResourceKey<EquipmentAsset>, EquipmentClientInfo> equipmentAssets;
    private PlayerModel wide, slim;
    private ArmorModelSet<PlayerModel> wideArmor, slimArmor;
    private ShieldModel shield;
    private TridentModel trident;
    private boolean closed;
    private int players, armorLayers, itemQuads, specialModels;
    private int actorBudgetSkipped, cooperativeOverruns;
    private long deadlineNanos = Long.MAX_VALUE;

    public NativeReplayActors(Map<UUID, CachedSkin> skins) { this(skins, key -> null); }
    public NativeReplayActors(Map<UUID, CachedSkin> skins, Function<ResourceKey<EquipmentAsset>, EquipmentClientInfo> equipmentAssets) {
        if (skins.size() > MAX_ACTORS) throw new IllegalArgumentException("Cached skin cap256");
        this.skins = Map.copyOf(skins);
        this.equipmentAssets = Objects.requireNonNull(equipmentAssets);
    }

    public Diagnostics diagnostics() { return new Diagnostics(players, armorLayers, itemQuads, specialModels, actorBudgetSkipped, cooperativeOverruns, closed); }

    public void render(SceneSnapshot scene, Map<Integer, TypeDefinition> types, Map<Integer, EquipmentDescriptor> equipment,
                       Map<TrackRef, SpatialInterpolation.SpatialPose> poses, double originX, double originY, double originZ,
                       long selectedTimeUs, ReplayMeshWriter output, Set<String> fidelity) {
        render(scene, types, equipment, poses, originX, originY, originZ, selectedTimeUs, output, fidelity, Long.MAX_VALUE);
    }

    public void render(SceneSnapshot scene, Map<Integer, TypeDefinition> types, Map<Integer, EquipmentDescriptor> equipment,
                       Map<TrackRef, SpatialInterpolation.SpatialPose> poses, double originX, double originY, double originZ,
                       long selectedTimeUs, ReplayMeshWriter output, Set<String> fidelity, long deadlineNanos) {
        render(scene, types, equipment, poses, originX, originY, originZ, selectedTimeUs, output, fidelity, deadlineNanos, Map.of());
    }

    public void render(SceneSnapshot scene, Map<Integer, TypeDefinition> types, Map<Integer, EquipmentDescriptor> equipment,
                       Map<TrackRef, SpatialInterpolation.SpatialPose> poses, double originX, double originY, double originZ,
                       long selectedTimeUs, ReplayMeshWriter output, Set<String> fidelity, long deadlineNanos,
                       Map<TrackRef, ReplayActorAnimation.Frame> animationFrames) {
        if (closed) throw new IllegalStateException("Native actors closed");
        Minecraft mc = Minecraft.getInstance();
        if (!mc.isSameThread()) throw new IllegalStateException("Native model resources belong to render owner");
        if (scene.entities().size() > MAX_ACTORS) throw new IllegalArgumentException("Actor cap256");
        if (selectedTimeUs < scene.stamp().timeUs()) throw new IllegalArgumentException("Cannot label a future actor snapshot with an earlier time");
        players = armorLayers = itemQuads = specialModels = actorBudgetSkipped = cooperativeOverruns = 0;
        this.deadlineNanos = deadlineNanos;
        var participants = new HashSet<UUID>();
        for (var boundary : scene.boundaries()) for (var participant : boundary.participants()) if (participant.uuid() != null) participants.add(participant.uuid());
        var ordered = new ArrayList<EntityState>();
        for (EntityState entity : scene.entities().values()) {
            TypeDefinition definition = types.get(entity.typeId());
            if (definition == null) fidelity.add("MISSING_ENTITY_TYPE");
            else if (definition.adapterKey().equals("expertpvp:player") || definition.adapterKey().equals("expertpvp:living_common")) ordered.add(entity);
        }
        ordered.sort(Comparator.<EntityState>comparingInt(e -> e.spawn().participantUuid() != null
                && (participants.isEmpty() || participants.contains(e.spawn().participantUuid())) ? 0 : 1)
            .thenComparing(EntityState::track, SceneSnapshot.TRACK_ORDER));
        for (int actorIndex = 0; actorIndex < ordered.size(); actorIndex++) {
            EntityState entity = ordered.get(actorIndex);
            TypeDefinition type = types.get(entity.typeId());
            if (type == null) { fidelity.add("MISSING_ENTITY_TYPE"); continue; }
            if (!type.adapterKey().equals("expertpvp:player") && !type.adapterKey().equals("expertpvp:living_common")) continue;
            if (budgetExpired(fidelity)) { actorBudgetSkipped = ordered.size() - actorIndex; break; }
            if (!type.typeKey().equals("minecraft:player")) fidelity.add("LOSSY_HUMANOID_ADAPTER:" + type.typeKey());
            SpatialInterpolation.SpatialPose pose = poses.get(entity.track());
            if (pose == null) pose = SpatialInterpolation.pose(scene, entity.track()).orElse(null);
            if (pose == null) { fidelity.add("UNKNOWN_ACTOR_POSITION"); continue; }
            boolean left = leftHanded(scene, entity.track(), fidelity);
            var fallback = entity.spawn().participantUuid() == null ? DefaultPlayerSkin.getDefaultSkin() : DefaultPlayerSkin.get(entity.spawn().participantUuid());
            CachedSkin cached = entity.spawn().participantUuid() == null ? null : skins.get(entity.spawn().participantUuid());
            if (cached == null) fidelity.add("MISSING_SKIN");
            boolean isSlim = cached == null ? fallback.model() == PlayerModelType.SLIM : cached.slim();
            String texture = cached == null ? fallback.body().texturePath().toString() : cached.textureKey();
            PlayerModel model = model(isSlim);
            noteOverrun(fidelity);
            if (budgetExpired(fidelity)) { actorBudgetSkipped = ordered.size() - actorIndex; break; }
            AnimationState animations = animationState(entity, selectedTimeUs);
            for (int visualIndex = scene.visuals().size() - 1; visualIndex >= 0; visualIndex--) {
                var visual = scene.visuals().get(visualIndex);
                if (!entity.track().equals(visual.track()) || !visual.attachment().adapterKey().equals(NativeHumanoidAnimationV1.KEY)) continue;
                try {
                    var sample = NativeHumanoidAnimationV1.decode(visual.attachment());
                    boolean exactDiscrete = selectedTimeUs == sample.timeUs();
                    animations = new AnimationState(animations.swingPhase(), animations.swingHand(), sample.rawWalkPosition(), Math.min(1, sample.walkSpeed()),
                        animations.use(), animations.useHand(), animations.useTicks(), animations.deathTicks(), !exactDiscrete && sample.walkSpeed() != 0);
                } catch (IllegalArgumentException failure) { fidelity.add("UNSUPPORTED_NATIVE_WALK_ADAPTER"); }
                break;
            }
            ReplayActorAnimation.Frame animationFrame = animationFrames.get(entity.track());
            if (animationFrame != null) animations = new AnimationState(animationFrame.swingPhase() == null ? animations.swingPhase() : animationFrame.swingPhase(),
                animationFrame.swingPhase() == null ? animations.swingHand() : animationFrame.swingHand(), animationFrame.walkPosition(), animationFrame.walkSpeed(),
                animations.use(), animations.useHand(), animations.useTicks(), animationFrame.deathTicks() == null ? animations.deathTicks() : animationFrame.deathTicks(), false);
            if (animations.approximateWalk()) fidelity.add("APPROXIMATE_NATIVE_WALK_PHASE_V1");
            AvatarRenderState state = state(entity, pose, animations, left, equipment, fidelity);
            if (animationFrame != null) state.ageInTicks = animationFrame.ageInTicks();
            var stack = new PoseStack();
            stack.translate(pose.x() - originX, pose.y() - originY, pose.z() - originZ);
            if (state.isCrouching) stack.translate(0, -.125 * state.scale, 0);
            stack.scale(state.scale, state.scale, state.scale);
            stack.mulPose(Axis.YP.rotationDegrees(180 - state.bodyRot));
            if (state.deathTime > 0) stack.mulPose(Axis.ZP.rotationDegrees(Math.min(1, (float) Math.sqrt(Math.max(0, (state.deathTime - 1) / 20 * 1.6))) * 90));
            else if (state.isFallFlying || state.isVisuallySwimming) stack.mulPose(Axis.XP.rotationDegrees(-90 - state.xRot));
            else if (state.pose == net.minecraft.world.entity.Pose.SLEEPING) {
                fidelity.add("UNSUPPORTED_SLEEPING_BED_ORIENTATION");
                stack.mulPose(Axis.ZP.rotationDegrees(90));
            }
            stack.scale(-.9375f, -.9375f, .9375f);
            stack.translate(0, -1.501, 0);
            model.setupAnim(state);
            noteOverrun(fidelity);
            if (budgetExpired(fidelity)) { actorBudgetSkipped = ordered.size() - actorIndex; break; }
            int light = light(scene, pose, fidelity);
            if (!state.isInvisible) {
                boolean hurting = hurt(entity, selectedTimeUs);
                int tint = hurting ? 0xFFFF8080 : 0xFFFFFFFF;
                if (hurting) fidelity.add("APPROXIMATE_HURT_OVERLAY");
                model.renderToBuffer(stack, output.vertexConsumer(new ReplayMaterial(texture, ReplayMaterial.Layer.CUTOUT)), light, OverlayTexture.NO_OVERLAY, tint);
                output.finish();
                noteOverrun(fidelity);
            }
            players++;
            armor(entity, state, isSlim, stack, light, equipment, output, fidelity);
            held(entity, state, model, left, stack, light, equipment, output, fidelity);
            if (output.truncated()) { fidelity.add("ACTOR_MESH_BUDGET"); break; }
        }
        output.finish();
    }

    private boolean budgetExpired(Set<String> fidelity) {
        if (deadlineNanos != Long.MAX_VALUE && System.nanoTime() >= deadlineNanos) { fidelity.add("ACTOR_WORK_PENDING"); return true; }
        return false;
    }
    private void noteOverrun(Set<String> fidelity) {
        if (deadlineNanos != Long.MAX_VALUE && System.nanoTime() > deadlineNanos) { cooperativeOverruns++; fidelity.add("NATIVE_ACTOR_CALL_OVERRUN"); }
    }

    private PlayerModel model(boolean isSlim) {
        var models = Minecraft.getInstance().getEntityModels();
        if (isSlim) { if (slim == null) slim = new PlayerModel(models.bakeLayer(ModelLayers.PLAYER_SLIM), true); return slim; }
        if (wide == null) wide = new PlayerModel(models.bakeLayer(ModelLayers.PLAYER), false);
        return wide;
    }

    private ArmorModelSet<PlayerModel> armorModels(boolean isSlim) {
        if (isSlim) {
            if (slimArmor == null) slimArmor = ArmorModelSet.bake(ModelLayers.PLAYER_SLIM_ARMOR, Minecraft.getInstance().getEntityModels(), part -> new PlayerModel(part, true));
            return slimArmor;
        }
        if (wideArmor == null) wideArmor = ArmorModelSet.bake(ModelLayers.PLAYER_ARMOR, Minecraft.getInstance().getEntityModels(), part -> new PlayerModel(part, false));
        return wideArmor;
    }

    public static AnimationState animationState(EntityState entity, long timeUs) {
        float swing = 0, walk = 0, speed = 0, useTicks = 0, death = 0;
        Hand swingHand = Hand.NONE, useHand = Hand.NONE;
        UseAnimation use = UseAnimation.NONE;
        boolean approximate = false;
        for (Animation animation : entity.animations()) {
            long elapsed = timeUs - animation.startTimeUs();
            if (elapsed < 0 || animation.durationUs() > 0 && elapsed > animation.durationUs()) continue;
            switch (animation.channel()) {
                case SWING -> { swing = (float) SpatialInterpolation.animationPhase(animation, timeUs); swingHand = animation.hand(); }
                case WALK -> { walk = (float) ((animation.walkPhase() == null ? animation.phase() : animation.walkPhase()) * Math.PI * 2); speed = animation.amplitude() == null ? 0 : animation.amplitude(); approximate = speed != 0; }
                case USE_ITEM -> {
                    if (animation.phase() < 1 && animation.hand() != Hand.NONE) {
                        use = animation.action() == null ? UseAnimation.NONE : animation.action();
                        useHand = animation.hand(); useTicks = elapsed / 50_000f;
                    }
                }
                case DEATH -> death = animation.durationUs() == 0 ? animation.phase() * 20 : (float) SpatialInterpolation.animationPhase(animation, timeUs) * 20;
                default -> { }
            }
        }
        return new AnimationState(swing, swingHand, walk, speed, use, useHand, useTicks, death, approximate);
    }

    private static boolean hurt(EntityState entity, long timeUs) {
        return entity.animations().stream().anyMatch(a -> a.channel() == AnimationChannel.HURT && a.phase() < 1
            && timeUs >= a.startTimeUs() && (a.durationUs() == 0 || timeUs - a.startTimeUs() <= a.durationUs()));
    }

    private static AvatarRenderState state(EntityState entity, SpatialInterpolation.SpatialPose pose, AnimationState a,
                                           boolean left, Map<Integer, EquipmentDescriptor> equipment, Set<String> fidelity) {
        var state = new AvatarRenderState(); // A fresh state for every actor; no old hand/use/visibility fields survive.
        state.mainArm = left ? HumanoidArm.LEFT : HumanoidArm.RIGHT;
        state.attackArm = arm(a.swingHand(), left);
        state.attackTime = a.swingPhase();
        state.walkAnimationPos = a.walkPosition();
        state.walkAnimationSpeed = a.walkSpeed();
        state.ageInTicks = entity.fields().ageUs() == null ? 0 : entity.fields().ageUs() / 50_000f;
        state.scale = entity.fields().scale() == null ? 1 : entity.fields().scale();
        state.bodyRot = number(pose.bodyYaw(), pose.yaw(), fidelity);
        float relativeHead = number(pose.headYaw(), pose.yaw(), fidelity) - state.bodyRot;
        state.yRot = (relativeHead + 540) % 360 - 180;
        state.xRot = number(pose.pitch(), null, fidelity);
        Pose poseKind = entity.fields().pose() == null ? Pose.STANDING : entity.fields().pose();
        state.pose = net.minecraft.world.entity.Pose.valueOf(poseKind.name());
        state.isCrouching = poseKind == Pose.CROUCHING;
        state.isVisuallySwimming = poseKind == Pose.SWIMMING;
        state.swimAmount = state.isVisuallySwimming ? 1 : 0;
        state.isFallFlying = poseKind == Pose.FALL_FLYING;
        state.isAutoSpinAttack = poseKind == Pose.SPIN_ATTACK;
        state.deathTime = a.deathTicks();
        if (!Set.of(Pose.STANDING, Pose.CROUCHING, Pose.SWIMMING, Pose.FALL_FLYING, Pose.DYING, Pose.SLEEPING).contains(poseKind)) fidelity.add("UNSUPPORTED_NATIVE_HUMANOID_POSE:" + poseKind);
        int visibility = entity.fields().visibility() == null ? 0 : entity.fields().visibility();
        state.isInvisible = (visibility & 1) != 0;
        if ((visibility & 4) != 0) fidelity.add("UNSUPPORTED_ACTOR_FIRE_OVERLAY");
        if ((visibility & 8) != 0) fidelity.add("UNSUPPORTED_ACTOR_GLOW_OUTLINE");
        state.useItemHand = a.useHand() == Hand.OFF ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
        state.isUsingItem = a.use() != UseAnimation.NONE;
        state.ticksUsingItem = a.useTicks();
        state.maxCrossbowChargeDuration = 25;
        ItemStack main = stack(descriptor(entity, EquipmentSlot.MAINHAND, equipment), fidelity);
        ItemStack off = stack(descriptor(entity, EquipmentSlot.OFFHAND, equipment), fidelity);
        state.rightHandItemStack = left ? off : main;
        state.leftHandItemStack = left ? main : off;
        state.rightArmPose = state.rightHandItemStack.isEmpty() ? HumanoidModel.ArmPose.EMPTY : HumanoidModel.ArmPose.ITEM;
        state.leftArmPose = state.leftHandItemStack.isEmpty() ? HumanoidModel.ArmPose.EMPTY : HumanoidModel.ArmPose.ITEM;
        if (state.isUsingItem) {
            HumanoidModel.ArmPose use = switch (a.use()) {
                case BLOCK -> HumanoidModel.ArmPose.BLOCK;
                case BOW -> HumanoidModel.ArmPose.BOW_AND_ARROW;
                case TRIDENT -> HumanoidModel.ArmPose.THROW_TRIDENT;
                case CROSSBOW -> HumanoidModel.ArmPose.CROSSBOW_CHARGE;
                case SPYGLASS -> HumanoidModel.ArmPose.SPYGLASS;
                case TOOT_HORN -> HumanoidModel.ArmPose.TOOT_HORN;
                case BRUSH -> HumanoidModel.ArmPose.BRUSH;
                default -> HumanoidModel.ArmPose.ITEM;
            };
            if (arm(a.useHand(), left) == HumanoidArm.RIGHT) state.rightArmPose = use; else state.leftArmPose = use;
            if (a.use() == UseAnimation.CROSSBOW || a.use() == UseAnimation.EAT || a.use() == UseAnimation.DRINK || a.use() == UseAnimation.SPEAR)
                fidelity.add("APPROXIMATE_USE_CONTEXT:" + a.use());
        }
        return state;
    }

    private static float number(Double value, Double fallback, Set<String> fidelity) {
        if (value != null) return value.floatValue();
        fidelity.add("UNKNOWN_ACTOR_ORIENTATION");
        return fallback == null ? 0 : fallback.floatValue();
    }
    private static HumanoidArm arm(Hand hand, boolean left) { return (hand == Hand.OFF) == left ? HumanoidArm.RIGHT : HumanoidArm.LEFT; }
    private static EquipmentDescriptor descriptor(EntityState e, EquipmentSlot slot, Map<Integer, EquipmentDescriptor> equipment) {
        return equipment.get(e.equipment().getOrDefault(slot, 0));
    }

    private static ItemStack stack(EquipmentDescriptor descriptor, Set<String> fidelity) {
        if (descriptor == null) return ItemStack.EMPTY;
        Identifier id = Identifier.tryParse(descriptor.itemKey());
        if (id == null || !BuiltInRegistries.ITEM.containsKey(id)) { fidelity.add("MISSING_ITEM_RESOURCE:" + descriptor.itemKey()); return ItemStack.EMPTY; }
        ItemStack stack = new ItemStack(BuiltInRegistries.ITEM.getValue(id), Math.clamp(descriptor.count(), 1, 99));
        if (descriptor.damage() != null) stack.set(DataComponents.DAMAGE, descriptor.damage());
        if (descriptor.maxDamage() != null) stack.set(DataComponents.MAX_DAMAGE, descriptor.maxDamage());
        if (descriptor.dyeRgb() != null) stack.set(DataComponents.DYED_COLOR, new DyedItemColor(descriptor.dyeRgb()));
        if (descriptor.glint() != null) stack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, descriptor.glint());
        if (descriptor.itemModel() != null) stack.set(DataComponents.ITEM_MODEL, Identifier.parse(descriptor.itemModel()));
        if (descriptor.customModel() != null) {
            var custom = descriptor.customModel();
            stack.set(DataComponents.CUSTOM_MODEL_DATA, new CustomModelData(custom.floats(), custom.flags(), custom.strings(), custom.colors()));
        }
        return stack;
    }

    public static Set<ResourceKey<EquipmentAsset>> equipmentKeys(Map<Integer, EquipmentDescriptor> equipment) {
        var result = new HashSet<ResourceKey<EquipmentAsset>>();
        for (EquipmentDescriptor descriptor : equipment.values()) {
            var item = stack(descriptor, new HashSet<>());
            var equippable = item.get(DataComponents.EQUIPPABLE);
            if (equippable != null) equippable.assetId().ifPresent(result::add);
            if (result.size() > 256) throw new IllegalArgumentException("Selected armor asset cap256");
        }
        return Set.copyOf(result);
    }

    private void armor(EntityState entity, AvatarRenderState state, boolean isSlim, PoseStack pose, int light,
                       Map<Integer, EquipmentDescriptor> equipment, ReplayMeshWriter output, Set<String> fidelity) {
        for (EquipmentSlot slot : List.of(EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET)) {
            if (budgetExpired(fidelity)) return;
            EquipmentDescriptor descriptor = descriptor(entity, slot, equipment);
            if (descriptor == null) continue;
            ItemStack item = stack(descriptor, fidelity);
            var equippable = item.get(DataComponents.EQUIPPABLE);
            var nativeSlot = net.minecraft.world.entity.EquipmentSlot.valueOf(slot.name());
            if (equippable == null || equippable.slot() != nativeSlot || equippable.assetId().isEmpty()) {
                fidelity.add("UNSUPPORTED_WORN_ITEM:" + descriptor.itemKey()); continue;
            }
            var info = equipmentAssets.apply(equippable.assetId().orElseThrow());
            var layerType = slot == EquipmentSlot.LEGS ? EquipmentClientInfo.LayerType.HUMANOID_LEGGINGS : EquipmentClientInfo.LayerType.HUMANOID;
            var layers = info == null ? List.<EquipmentClientInfo.Layer>of() : info.getLayers(layerType);
            if (layers.isEmpty()) { fidelity.add("MISSING_ARMOR_RESOURCE:" + descriptor.itemKey()); continue; }
            if (layers.size() > 32) { fidelity.add("ARMOR_LAYER_BUDGET"); continue; }
            PlayerModel model = armorModels(isSlim).get(nativeSlot);
            noteOverrun(fidelity);
            if (budgetExpired(fidelity)) return;
            model.setupAnim(state);
            noteOverrun(fidelity);
            var foil = Boolean.TRUE.equals(descriptor.glint()) ? ReplayMaterial.Foil.ARMOR : ReplayMaterial.Foil.NONE;
            for (var layer : layers) {
                if (budgetExpired(fidelity)) return;
                int color = 0xFFFFFFFF;
                if (layer.dyeable().isPresent()) {
                    var undyed = layer.dyeable().orElseThrow().colorWhenUndyed();
                    if (descriptor.dyeRgb() == null && undyed.isEmpty()) continue;
                    color = 0xFF000000 | (descriptor.dyeRgb() != null ? descriptor.dyeRgb() : undyed.orElseThrow());
                }
                if (layer.usePlayerTexture()) { fidelity.add("UNSUPPORTED_ARMOR_PLAYER_TEXTURE"); continue; }
                var material = new ReplayMaterial(layer.getTextureLocation(layerType).toString(), ReplayMaterial.Layer.CUTOUT, foil);
                model.renderToBuffer(pose, output.vertexConsumer(material), light, OverlayTexture.NO_OVERLAY, color);
                output.finish();
                foil = ReplayMaterial.Foil.NONE;
                noteOverrun(fidelity);
                armorLayers++;
            }
            if (descriptor.trim() != null) fidelity.add("UNSUPPORTED_ARMOR_TRIM_CONTEXT");
        }
    }

    private void held(EntityState entity, AvatarRenderState state, PlayerModel model, boolean left, PoseStack pose, int light,
                      Map<Integer, EquipmentDescriptor> equipment, ReplayMeshWriter output, Set<String> fidelity) {
        for (EquipmentSlot slot : List.of(EquipmentSlot.MAINHAND, EquipmentSlot.OFFHAND)) {
            if (budgetExpired(fidelity)) return;
            var descriptor = descriptor(entity, slot, equipment);
            if (descriptor == null) continue;
            HumanoidArm hand = arm(slot == EquipmentSlot.MAINHAND ? Hand.MAIN : Hand.OFF, left);
            boolean leftHand = hand == HumanoidArm.LEFT;
            pose.pushPose();
            try {
                model.translateToHand(state, hand, pose);
                pose.mulPose(Axis.XP.rotationDegrees(-90));
                pose.mulPose(Axis.YP.rotationDegrees(180));
                pose.translate((leftHand ? -1 : 1) / 16f, .125, -.625);
                itemGeometry(descriptor, leftHand ? ItemDisplayContext.THIRD_PERSON_LEFT_HAND : ItemDisplayContext.THIRD_PERSON_RIGHT_HAND,
                    pose, light, (int) (entity.track().trackId() ^ entity.track().generation()), output, fidelity);
            } finally { pose.popPose(); }
        }
    }

    /** Immediate native item geometry at a caller-owned relative pose; no live owner, world or submit queue. */
    public void renderItem(EquipmentDescriptor descriptor, ItemDisplayContext display, PoseStack ownPose, int light, int seed,
                           ReplayMeshWriter output, Set<String> fidelity) {
        if (closed) throw new IllegalStateException("Native actors closed");
        if (!Minecraft.getInstance().isSameThread()) throw new IllegalStateException("Native item resources belong to render owner");
        long prior = deadlineNanos;
        deadlineNanos = Long.MAX_VALUE;
        try { itemGeometry(descriptor, display, ownPose, light, seed, output, fidelity); }
        finally { deadlineNanos = prior; }
    }

    private void itemGeometry(EquipmentDescriptor descriptor, ItemDisplayContext display, PoseStack pose, int light, int seed,
                              ReplayMeshWriter output, Set<String> fidelity) {
        ItemStack item = stack(descriptor, fidelity);
        if (item.isEmpty()) return;
        var captured = new CapturedItem();
        Minecraft.getInstance().getItemModelResolver().updateForTopItem(captured, item, display, null, null, seed);
        noteOverrun(fidelity);
        if (captured.truncated) fidelity.add("ITEM_MODEL_BUDGET");
        if (captured.animated) fidelity.add("APPROXIMATE_ITEM_MODEL_ANIMATION");
        for (var layer : captured.layers) {
            if (budgetExpired(fidelity)) return;
            pose.pushPose();
            try {
                layer.transform.apply(display.leftHand(), pose.last());
                if (layer.special) special(descriptor, pose, light, output, fidelity);
                else for (BakedQuad quad : layer.quads) {
                    if (quad.sprite().contents().name().getPath().equals("missingno")) fidelity.add("MISSING_ITEM_MODEL:" + descriptor.itemKey());
                    int tint = quad.tintIndex() >= 0 && quad.tintIndex() < layer.tints.length ? layer.tints[quad.tintIndex()] : -1;
                    var foil = layer.foil == ItemStackRenderState.FoilType.NONE ? ReplayMaterial.Foil.NONE : ReplayMaterial.Foil.ITEM;
                    var material = new ReplayMaterial(quad.sprite().atlasLocation().toString(), layer.translucent ? ReplayMaterial.Layer.TRANSLUCENT : ReplayMaterial.Layer.CUTOUT, foil);
                    var consumer = output.vertexConsumer(material);
                    consumer.putBulkData(pose.last(), quad, (tint >> 16 & 255) / 255f, (tint >> 8 & 255) / 255f, (tint & 255) / 255f, (tint >>> 24) / 255f, light, OverlayTexture.NO_OVERLAY);
                    output.finish();
                    itemQuads++;
                    if (output.truncated()) break;
                }
            } finally { pose.popPose(); }
        }
        output.finish();
    }

    private void special(EquipmentDescriptor descriptor, PoseStack pose, int light, ReplayMeshWriter output, Set<String> fidelity) {
        var foil = Boolean.TRUE.equals(descriptor.glint()) ? ReplayMaterial.Foil.ITEM : ReplayMaterial.Foil.NONE;
        pose.pushPose();
        pose.scale(1, -1, -1);
        if (descriptor.itemKey().equals("minecraft:shield")) {
            if (shield == null) shield = new ShieldModel(Minecraft.getInstance().getEntityModels().bakeLayer(ModelLayers.SHIELD));
            var material = ModelBakery.NO_PATTERN_SHIELD;
            var sprite = Minecraft.getInstance().getAtlasManager().get(material);
            shield.renderToBuffer(pose, sprite.wrap(output.vertexConsumer(new ReplayMaterial(material.atlasLocation().toString(), ReplayMaterial.Layer.CUTOUT, foil))), light, OverlayTexture.NO_OVERLAY);
            output.finish();
            specialModels++;
        } else if (descriptor.itemKey().equals("minecraft:trident")) {
            if (trident == null) trident = new TridentModel(Minecraft.getInstance().getEntityModels().bakeLayer(ModelLayers.TRIDENT));
            trident.renderToBuffer(pose, output.vertexConsumer(new ReplayMaterial(TridentModel.TEXTURE.toString(), ReplayMaterial.Layer.CUTOUT, foil)), light, OverlayTexture.NO_OVERLAY);
            output.finish();
            specialModels++;
        } else {
            fidelity.add("UNSUPPORTED_SPECIAL_ITEM_MODEL:" + descriptor.itemKey());
            if (foil != ReplayMaterial.Foil.NONE) fidelity.add("UNSUPPORTED_SPECIAL_ITEM_GLINT:" + descriptor.itemKey());
        }
        pose.popPose();
    }

    private static boolean leftHanded(SceneSnapshot scene, TrackRef track, Set<String> fidelity) {
        for (int i = scene.visuals().size() - 1; i >= 0; i--) {
            var visual = scene.visuals().get(i);
            if (!track.equals(visual.track()) || !visual.attachment().adapterKey().equals("expertpvp:humanoid")) continue;
            var attachment = visual.attachment();
            if (attachment.adapterVersion() == 1 && attachment.data() instanceof OpaqueVisual raw && raw.bytes().size() == 2
                && raw.bytes().at(0) == 1 && (raw.bytes().at(1) & ~1) == 0) return (raw.bytes().at(1) & 1) != 0;
            fidelity.add("UNSUPPORTED_HUMANOID_HANDEDNESS");
            break;
        }
        return false;
    }

    private static int light(SceneSnapshot scene, SpatialInterpolation.SpatialPose pose, Set<String> fidelity) {
        int x = (int) Math.floor(pose.x()), y = (int) Math.floor(pose.y() + 1), z = (int) Math.floor(pose.z());
        var section = scene.sections().get(new SectionPos(Math.floorDiv(x, 16), Math.floorDiv(y, 16), Math.floorDiv(z, 16)));
        int index = Math.floorMod(x, 16) + 16 * Math.floorMod(z, 16) + 256 * Math.floorMod(y, 16);
        Bytes block = section == null ? Bytes.EMPTY : section.sourcePage().blockLight();
        Bytes sky = section == null ? Bytes.EMPTY : section.sourcePage().skyLight();
        if (block.size() != 2048) fidelity.add("MISSING_ACTOR_BLOCK_LIGHT");
        if (sky.size() != 2048) fidelity.add("MISSING_ACTOR_SKY_LIGHT");
        return LightTexture.pack(nibble(block, index, 0), nibble(sky, index, 15));
    }
    private static int nibble(Bytes data, int index, int fallback) { return data.size() == 2048 ? (data.at(index / 2) >>> ((index & 1) * 4)) & 15 : fallback; }

    private static final class CapturedItem extends ItemStackRenderState {
        final List<CapturedLayer> layers = new ArrayList<>();
        boolean truncated, animated;
        int totalQuads;
        @Override public void clear() { layers.clear(); truncated = animated = false; totalQuads = 0; }
        @Override public void ensureCapacity(int size) { if (size < 0 || size > MAX_ITEM_LAYERS) truncated = true; }
        @Override public void setAnimated() { animated = true; }
        @Override public boolean isAnimated() { return animated; }
        @Override public boolean isEmpty() { return layers.isEmpty(); }
        @Override public LayerRenderState newLayer() {
            var result = new CapturedLayer();
            if (layers.size() < MAX_ITEM_LAYERS) layers.add(result); else truncated = true;
            return result;
        }
        private final class CapturedLayer extends LayerRenderState {
            final List<BakedQuad> quads = new ArrayList<>();
            ItemTransform transform = ItemTransform.NO_TRANSFORM;
            int[] tints = new int[0];
            boolean special, translucent;
            FoilType foil = FoilType.NONE;
            @Override public List<BakedQuad> prepareQuadList() {
                return new AbstractList<>() {
                    public BakedQuad get(int i) { return quads.get(i); }
                    public int size() { return quads.size(); }
                    @Override public boolean add(BakedQuad quad) { if (totalQuads >= MAX_ITEM_QUADS) { truncated = true; return false; } totalQuads++; return quads.add(quad); }
                };
            }
            @Override public void setTransform(ItemTransform transform) { this.transform = Objects.requireNonNull(transform); }
            @Override public int[] prepareTintLayers(int count) {
                if (count < 0 || count > 256) throw new IllegalArgumentException("Item tint layer cap256");
                if (tints.length < count) { tints = new int[count]; Arrays.fill(tints, -1); }
                return tints;
            }
            @Override public void setRenderType(RenderType type) { translucent = type.sortOnUpload(); }
            @Override public void setFoilType(FoilType foil) { this.foil = foil; }
            @Override public <T> void setupSpecialModel(SpecialModelRenderer<T> ignored, T argument) { special = true; }
        }
    }

    @Override public void close() {
        closed = true;
        wide = slim = null;
        wideArmor = slimArmor = null;
        shield = null;
        trident = null;
        skins = Map.of();
        equipmentAssets = key -> null;
    }
}
