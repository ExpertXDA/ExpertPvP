package dev.expertpvp.test;

import net.fabricmc.api.ModInitializer;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;

/** Early registration in the TEST MOD only. The fixture is an actual non-vanilla EntityType. */
public final class ReplayP2FixtureMod implements ModInitializer {
    public static final Identifier UNSUPPORTED_ID = Identifier.fromNamespaceAndPath("expertpvp_test", "p2_unsupported");
    public static EntityType<UnsupportedEntity> unsupported;

    @Override public void onInitialize() {
        if (!Boolean.getBoolean("expertpvp.replayP2")) return;
        ResourceKey<EntityType<?>> key = ResourceKey.create(Registries.ENTITY_TYPE, UNSUPPORTED_ID);
        unsupported = Registry.register(BuiltInRegistries.ENTITY_TYPE, key,
                EntityType.Builder.<UnsupportedEntity>of(UnsupportedEntity::new, MobCategory.MISC)
                        .sized(.6f, .9f).noSave().clientTrackingRange(8).updateInterval(1).build(key));
    }

    /** No AI/custom visual adapter: precisely the unsupported-type fallback fixture. */
    public static final class UnsupportedEntity extends Entity {
        public UnsupportedEntity(EntityType<?> type, Level level) { super(type, level); }
        @Override protected void defineSynchedData(SynchedEntityData.Builder builder) { /* Base Entity fields are sufficient. */ }
        @Override protected void readAdditionalSaveData(ValueInput input) { /* This noSave fixture has no additional state. */ }
        @Override protected void addAdditionalSaveData(ValueOutput output) { /* This noSave fixture has no additional state. */ }
        @Override public boolean hurtServer(ServerLevel level, DamageSource source, float amount) { return false; }
    }
}
