package dev.expertpvp.replay.render;

import dev.expertpvp.replay.model.EprjModel.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Literal time/channel fixtures; actual native model/material correctness still requires client PNG proof. */
final class NativeReplayActorsTest {
    private static EntityState actor(long id, Animation... animations) {
        var fields = new EntityFields(new Position(0, 0, 0), new Rotation(0, 0), new BodyHead(0, 0),
            new Velocity(0, 0, 0), Pose.STANDING, 0, new Bounds(-.3f, 0, -.3f, .3f, 1.8f, .3f), 1f, 0L, null, 0L);
        return new EntityState(new EntitySpawn(new TrackRef(id, 1), 1, 1, (int) id, new UUID(0, id), fields),
            fields, Map.of(), List.of(animations), null, 0, new Stamp(0, id, 0));
    }

    @Test void nativeSwingUsesRecordedPhaseAndHandAndDoesNotRunBeforeBirthOrAfterEnd() {
        var a = actor(1, new Animation(AnimationChannel.SWING, 1_000_000, 500_000, .1f, Hand.OFF, null, null, null, null));
        assertEquals(0, NativeReplayActors.animationState(a, 999_999).swingPhase());
        var middle = NativeReplayActors.animationState(a, 1_250_000);
        assertEquals(.6f, middle.swingPhase(), .000001f);
        assertEquals(Hand.OFF, middle.swingHand());
        assertEquals(1, NativeReplayActors.animationState(a, 1_500_000).swingPhase());
        assertEquals(0, NativeReplayActors.animationState(a, 1_500_001).swingPhase());
    }

    @Test void legacyWalkUsesNormalizedCycleButNeverClaimsExactNativePhase() {
        var a = actor(1, new Animation(AnimationChannel.WALK, 0, 0, 0, Hand.NONE, .5f, .25f, null, null));
        var state = NativeReplayActors.animationState(a, 2_000_000);
        assertEquals(Math.PI / 2, state.walkPosition(), .000001);
        assertEquals(.5f, state.walkSpeed());
        assertTrue(state.approximateWalk(), "Modulo2pi capture cannot recover the native raw phase before the0.6662 transform");
    }

    @Test void useItemKeepsRecordedActionAndOffHandWithoutInventingItemDuration() {
        var a = actor(1, new Animation(AnimationChannel.USE_ITEM, 100_000, 1_000_000, 0, Hand.OFF, null, null, 750_000L, UseAnimation.BLOCK));
        var state = NativeReplayActors.animationState(a, 350_000);
        assertEquals(UseAnimation.BLOCK, state.use());
        assertEquals(Hand.OFF, state.useHand());
        assertEquals(5, state.useTicks());
        assertEquals(UseAnimation.NONE, NativeReplayActors.animationState(a, 1_100_001).use());
    }

    @Test void nativeDeathClockAndTwoActorStateDoNotShareMutableAnimationFields() {
        var dying = actor(1, new Animation(AnimationChannel.DEATH, 500_000, 0, .15f, Hand.NONE, null, null, null, null));
        var swing = actor(2, new Animation(AnimationChannel.SWING, 500_000, 500_000, 0, Hand.MAIN, null, null, null, null));
        var first = NativeReplayActors.animationState(dying, 650_000);
        var other = NativeReplayActors.animationState(swing, 650_000);
        assertEquals(3, first.deathTicks(), .000001f);
        assertEquals(0, other.deathTicks());
        assertEquals(.3f, other.swingPhase(), .000001f);
        assertEquals(first, NativeReplayActors.animationState(dying, 650_000));
        var alive = actor(3, new Animation(AnimationChannel.DEATH, 500_000, 0, 0, Hand.NONE, null, null, null, null),
            new Animation(AnimationChannel.USE_ITEM, 500_000, 0, 1, Hand.NONE, null, null, 0L, UseAnimation.NONE));
        assertEquals(0, NativeReplayActors.animationState(alive, 50_000_000).deathTicks());
        assertEquals(UseAnimation.NONE, NativeReplayActors.animationState(alive, 50_000_000).use());
    }

    @Test void cachedSkinSelectorsRejectPathsAndBoundLifetimeWithoutFetchingResources() {
        assertThrows(IllegalArgumentException.class, () -> new NativeReplayActors.CachedSkin("https://skin.invalid/a.png", false));
        assertThrows(IllegalArgumentException.class, () -> new NativeReplayActors.CachedSkin("minecraft:../secret", false));
        Map<UUID, NativeReplayActors.CachedSkin> input = new HashMap<>();
        for (int n = 0; n < 257; n++) input.put(new UUID(0, n), new NativeReplayActors.CachedSkin("minecraft:textures/entity/player/wide/steve.png", false));
        assertThrows(IllegalArgumentException.class, () -> new NativeReplayActors(input));
        var helper = new NativeReplayActors(Map.of());
        helper.close();
        helper.close();
        assertTrue(helper.diagnostics().closed());
        assertThrows(IllegalStateException.class, () -> helper.render(null, null, null, null, 0, 0, 0, 0, null, null));
    }
}
