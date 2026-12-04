package dev.expertpvp.replay.independent;

import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.playback.SceneMaterializer;
import dev.expertpvp.replay.playback.SceneSnapshot;
import dev.expertpvp.replay.storage.EprjWire;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** Contract assertions with literal expected states; does not use production hashes as its only oracle. */
final class IndependentSceneInvariantTest {
    private static final SectionPos NEGATIVE = new SectionPos(-2, -1, 3);
    private static final EpochBegin EPOCH = new EpochBegin(1, "minecraft:overworld", -32, -16, 48, Reason.MATCH_START, 3L);

    @Test void format08_sparseUnknownIsDistinctFromKnownAirAndCoordinatesStaySigned() {
        Map<Long, SectionPage> pages = new HashMap<>();
        pages.put(7L, independentlyPackedPage(7, true));
        SceneMaterializer reducer = initial(pages, 7);
        var section = reducer.snapshot().sections().get(NEGATIVE);
        assertNotNull(section);
        assertEquals(-32, reducer.snapshot().epoch().originX());
        assertEquals(-16, reducer.snapshot().epoch().originY());
        assertEquals(48, reducer.snapshot().epoch().originZ());
        assertTrue(section.cells().knownAt(63));
        assertEquals(1, section.cells().stateAt(63), "KNOWN AIR remains a real observed block");
        assertFalse(section.cells().knownAt(64));
        assertEquals(0, section.cells().stateAt(64), "UNKNOWN never becomes AIR");
        assertEquals(4, section.cells().stateAt(4095));
        assertEquals(4095, 15 + 16 * 15 + 256 * 15);
    }

    @Test void format11_twoOppositeEditsInSameTickAreAppliedInEventOrder() {
        Map<Long, SectionPage> pages = Map.of(7L, independentlyPackedPage(7, false));
        SceneMaterializer reducer = initial(pages, 7);
        SceneSnapshot before = reducer.snapshot();
        reducer.accept(at(2, 3, 7, new BlockChange(1, NEGATIVE, 1, 0, 2, 4, Provenance.CLIENT_OBSERVED, null)));
        assertEquals(4, reducer.snapshot().sections().get(NEGATIVE).cells().stateAt(0));
        reducer.accept(at(2, 4, 7, new BlockChange(1, NEGATIVE, 1, 0, 4, 2, Provenance.CLIENT_OBSERVED, null)));
        assertEquals(2, reducer.snapshot().sections().get(NEGATIVE).cells().stateAt(0));
        assertEquals(2, before.sections().get(NEGATIVE).cells().stateAt(0), "Published snapshots are immutable");
        assertEquals(new Stamp(2, 4, 7), reducer.snapshot().stamp());
    }

    @Test void format11_trackGenerationAndTeleportAreRealInterpolationBarriers() {
        Map<Long, SectionPage> pages = Map.of(7L, independentlyPackedPage(7, false));
        SceneMaterializer reducer = initial(pages, 7);
        TrackRef first = new TrackRef(8, 1), second = new TrackRef(8, 2);
        reducer.accept(at(2, 3, 2, spawn(first, new Position(0, 4096, 0), Pose.STANDING)));
        SceneSnapshot firstLifetime = reducer.snapshot();
        reducer.accept(at(3, 4, 3, new EntityDespawn(first, Reason.CHUNK_UNLOAD)));
        reducer.accept(at(4, 5, 4, spawn(second, new Position(-4096, 8192, 0), Pose.CROUCHING)));
        SceneSnapshot secondLifetime = reducer.snapshot();
        assertEquals(Set.of(second), secondLifetime.entities().keySet());
        assertEquals(new Position(0, 4096, 0), firstLifetime.entities().get(first).fields().position());
        assertEquals(Pose.CROUCHING, secondLifetime.entities().get(second).fields().pose());
        assertFalse(SceneSnapshot.canInterpolate(firstLifetime, secondLifetime, first));
        assertFalse(SceneSnapshot.canInterpolate(firstLifetime, secondLifetime, second));
        AbsolutePose absolute = new AbsolutePose(1.5, 2, 3.5, 40000, 12, 1234, 2345);
        reducer.accept(at(5, 6, 5, new EntityTeleport(second, absolute)));
        SceneSnapshot teleported = reducer.snapshot();
        assertEquals(absolute, teleported.entities().get(second).absolutePose());
        assertNull(teleported.entities().get(second).fields().position());
        assertEquals(6, teleported.entities().get(second).teleportEventSeq());
        assertFalse(SceneSnapshot.canInterpolate(secondLifetime, teleported, second));
    }

    @Test void format12_gapAndLaterObservedSingleCellSurviveCheckpointRestore() throws Exception {
        Map<Long, SectionPage> pages = new HashMap<>();
        pages.put(7L, independentlyPackedPage(7, false));
        SceneMaterializer reducer = initial(pages, 7);
        GapEvent gap = gap();
        reducer.accept(at(5, 3, 5, gap));
        assertFalse(reducer.snapshot().sections().get(NEGATIVE).cells().knownAt(17));
        reducer.accept(at(6, 4, 6, new BlockChange(1, NEGATIVE, 1, 17, 0, 2, Provenance.CLIENT_OBSERVED, null)));
        SceneSnapshot beforeCheckpoint = reducer.snapshot();
        assertTrue(beforeCheckpoint.sections().get(NEGATIVE).cells().knownAt(17));
        assertFalse(beforeCheckpoint.sections().get(NEGATIVE).cells().knownAt(18));
        assertEquals(Coverage.UNKNOWN, beforeCheckpoint.sections().get(NEGATIVE).assignment().coverage());
        var exported = reducer.exportCheckpoint(section -> {
            SectionPage derived = SceneMaterializer.packPage(section, 8);
            pages.put(8L, derived);
            return derived;
        });
        SceneMaterializer restored = new SceneMaterializer(pages::get);
        restored.restore(exported.checkpoint());
        SceneSnapshot afterCheckpoint = restored.snapshot();
        assertTrue(afterCheckpoint.sections().get(NEGATIVE).cells().knownAt(17), "An observed post-GAP cell is retained");
        assertEquals(2, afterCheckpoint.sections().get(NEGATIVE).cells().stateAt(17));
        assertFalse(afterCheckpoint.sections().get(NEGATIVE).cells().knownAt(18), "The rest of the section remains unknown");
        assertEquals(List.of(gap), afterCheckpoint.gaps());
        assertEquals(logicalFingerprint(beforeCheckpoint), logicalFingerprint(afterCheckpoint));
    }

    @Test void format12_hostileKnownCheckpointCannotPaintOverEarlierGap() {
        Map<Long, SectionPage> pages = Map.of(7L, independentlyPackedPage(7, false));
        SectionState staleKnown = state(7, 1, 2, 1);
        Checkpoint hostile = new Checkpoint(new Stamp(10, 4, 10), EPOCH, 3L, List.of(staleKnown), List.of(), List.of(), List.of(), List.of(gap()));
        SceneMaterializer restored = new SceneMaterializer(pages::get);
        restored.restore(hostile);
        assertEquals(Coverage.UNKNOWN, restored.snapshot().sections().get(NEGATIVE).assignment().coverage());
        assertFalse(restored.snapshot().sections().get(NEGATIVE).cells().knownAt(0));
        assertFalse(restored.snapshot().sections().get(NEGATIVE).cells().knownAt(4095));
        assertEquals(1, restored.snapshot().gaps().size());
    }

    @Test void format12_laterRebaselineMayStartNewKnownCoverageWithoutRewritingHistory() {
        Map<Long, SectionPage> pages = Map.of(7L, independentlyPackedPage(7, false));
        SectionState fresh = state(7, 15, 8, 15);
        Checkpoint afterGap = new Checkpoint(new Stamp(15, 8, 15), EPOCH, 3L, List.of(fresh), List.of(), List.of(), List.of(), List.of(gap()));
        SceneMaterializer restored = new SceneMaterializer(pages::get);
        restored.restore(afterGap);
        assertTrue(restored.snapshot().sections().get(NEGATIVE).cells().knownAt(0));
        assertEquals(15, restored.snapshot().sections().get(NEGATIVE).assignment().coverageStart());
        assertEquals(List.of(gap()), restored.snapshot().gaps(), "Historical missing interval remains explicit");
    }

    @Test void format08_12_emptyPageHasNoPaletteOrCellBytes() {
        SectionPage empty = new SectionPage(9, List.of(), 0, Bytes.EMPTY, KnownMaskMode.EMPTY, Bytes.EMPTY,
                Bytes.EMPTY, Bytes.EMPTY, null, List.of(), Bytes.EMPTY);
        var cells = SceneMaterializer.decode(empty);
        for (int index = 0; index < 4096; index++) {
            assertFalse(cells.knownAt(index));
            assertEquals(0, cells.stateAt(index));
        }
    }

    @Test void format11_roundBoundaryIsNotAnEpochAndEpochChangeIsAnInterpolationBarrier() {
        Map<Long, SectionPage> pages = Map.of(7L, independentlyPackedPage(7, false));
        SceneMaterializer reducer = initial(pages, 7);
        TrackRef track = new TrackRef(8, 1);
        reducer.accept(at(2, 3, 2, spawn(track, new Position(0, 4096, 0), Pose.STANDING)));
        UUID match = UUID.fromString("01234567-89ab-cdef-0123-456789abcdef");
        reducer.accept(at(3, 4, 3, new MatchRoundEvent(MatchSignal.ROUND_END, match, 3L, 1L, "generic-manual", 1,
                "round-end", SignalSource.MANUAL, 1, List.of(new Participant(null, track, null)), Outcome.UNKNOWN, Reason.ROUND_BOUNDARY)));
        assertEquals(1, reducer.snapshot().epoch().epochId());
        assertTrue(reducer.snapshot().entities().containsKey(track), "A round boundary does not invent entity despawns");
        reducer.accept(at(4, 5, 4, new MatchRoundEvent(MatchSignal.ROUND_START, match, 4L, 1L, "generic-manual", 1,
                "round-start", SignalSource.MANUAL, 1, List.of(new Participant(null, track, null)), Outcome.UNKNOWN, Reason.ROUND_BOUNDARY)));
        SceneSnapshot before = reducer.snapshot();
        assertEquals(4L, before.roundId());
        reducer.accept(at(5, 6, 5, new EpochBegin(2, "minecraft:the_nether", 0, 80, 0, Reason.DIMENSION_CHANGE, 4L)));
        SceneSnapshot after = reducer.snapshot();
        assertEquals(2, after.epoch().epochId());
        assertTrue(after.sections().isEmpty());
        assertTrue(after.entities().isEmpty());
        assertEquals(2, after.boundaries().size(), "Match/round history survives an arena epoch change");
        assertFalse(SceneSnapshot.canInterpolate(before, after, track));
    }

    @Test void format11_12_checkpointEntityWirePreservesEquipmentAnimationAndUnknownSpatialGroups() throws Exception {
        Map<Long, SectionPage> pages = Map.of(7L, independentlyPackedPage(7, false));
        SceneMaterializer reducer = initial(pages, 7);
        TrackRef track = new TrackRef(8, 1);
        reducer.accept(at(2, 3, 2, spawn(track, new Position(0, 4096, 0), Pose.STANDING)));
        reducer.accept(at(3, 4, 3, new EntityAppearance(track, Map.of(EquipmentSlot.MAINHAND, 4, EquipmentSlot.OFFHAND, 5))));
        assertEquals(5, reducer.snapshot().entities().get(track).equipment().get(EquipmentSlot.OFFHAND));
        EntityAppearance clearOffhand = new EntityAppearance(track, Map.of(EquipmentSlot.MAINHAND, 4, EquipmentSlot.OFFHAND, 0));
        EventBatch clearBatch = new EventBatch(FrameType.ENTITY_EVENTS, List.of(at(4, 5, 4, clearOffhand)));
        EventBatch clearDecoded = (EventBatch) EprjWire.decodePayload(FrameType.ENTITY_EVENTS,
                EprjWire.encodePayload(FrameType.ENTITY_EVENTS, clearBatch, 4), 4);
        assertEquals(clearOffhand, clearDecoded.events().getFirst().event(), "Wire preserves the explicitly encoded empty slot");
        reducer.accept(clearDecoded.events().getFirst());
        assertEquals(0, reducer.snapshot().entities().get(track).equipment().getOrDefault(EquipmentSlot.OFFHAND, 0));
        Animation swing = new Animation(AnimationChannel.SWING, 2, 1000, .25f, Hand.MAIN, null, null, null, null);
        reducer.accept(at(5, 6, 5, new EntityAnimation(track, swing)));
        Checkpoint ordinary = reducer.exportCheckpoint(section -> { throw new AssertionError("Unchanged section should retain its content page"); }).checkpoint();
        Checkpoint decoded = (Checkpoint) EprjWire.decodePayload(FrameType.CHECKPOINT,
                EprjWire.encodePayload(FrameType.CHECKPOINT, ordinary, 5), 5);
        SceneMaterializer restored = new SceneMaterializer(pages::get);
        restored.restore(decoded);
        EntityState normal = restored.snapshot().entities().get(track);
        assertEquals(0, normal.teleportEventSeq(), "No-teleport sentinel is the representable V64 zero");
        assertEquals(new Position(0, 4096, 0), normal.fields().position());
        assertEquals(Map.of(EquipmentSlot.MAINHAND, 4), normal.equipment(), "Canonical current state omits empty slots");
        assertEquals(0, normal.equipment().getOrDefault(EquipmentSlot.OFFHAND, 0));
        assertEquals(List.of(swing), normal.animations());
        reducer.accept(at(6, 7, 6, new GapEvent(GapScope.TRACK, null, null, track, 6, null,
                null, null, Reason.QUEUE_OVERFLOW, Quality.PARTIAL)));
        Checkpoint missing = reducer.exportCheckpoint(section -> { throw new AssertionError(); }).checkpoint();
        Checkpoint missingDecoded = (Checkpoint) EprjWire.decodePayload(FrameType.CHECKPOINT,
                EprjWire.encodePayload(FrameType.CHECKPOINT, missing, 6), 6);
        SceneMaterializer unknown = new SceneMaterializer(pages::get);
        unknown.restore(missingDecoded);
        EntityState unavailable = unknown.snapshot().entities().get(track);
        assertNull(unavailable.fields().position(), "Missing spatial data is not replaced by initial spawn position");
        assertNull(unavailable.fields().rotation());
        assertNull(unavailable.fields().bodyHead());
        assertEquals(new Position(0, 4096, 0), unavailable.spawn().fields().position(), "Initial provenance remains separate from missing current state");
        assertEquals(List.of(swing), unavailable.animations());
    }

    private static SceneMaterializer initial(Map<Long, SectionPage> pages, long page) {
        SceneMaterializer reducer = new SceneMaterializer(pages::get);
        reducer.accept(at(0, 1, 0, EPOCH));
        reducer.accept(at(1, 2, 1, state(page, 1, 2, 1)));
        return reducer;
    }

    private static SectionState state(long page, long captureUs, long captureSeq, long start) {
        return new SectionState(1, NEGATIVE, 1, page, captureUs, captureSeq, start, null, Coverage.KNOWN, Reason.MATCH_START, 0);
    }

    private static GapEvent gap() {
        return new GapEvent(GapScope.SECTION, null, new SectionRef(1, NEGATIVE, 1), null,
                5, 10L, null, null, Reason.QUEUE_OVERFLOW, Quality.PARTIAL);
    }

    private static EntitySpawn spawn(TrackRef track, Position position, Pose pose) {
        return new EntitySpawn(track, 1, 1, 19, null,
                new EntityFields(position, new Rotation(0, 0), new BodyHead(0, 0), null, pose, null, null, 1f, null, null, 0L));
    }

    private static TimedEvent at(long time, long sequence, long tick, Event event) {
        return new TimedEvent(new Stamp(time, sequence, tick), event);
    }

    private static SectionPage independentlyPackedPage(long id, boolean sparse) {
        List<Integer> palette = List.of(0, 1, 2, 4);
        byte[] packed = new byte[1024], mask = new byte[512];
        Arrays.fill(mask, (byte) 255);
        for (int index = 0; index < 4096; index++) {
            int local = index == 63 ? 1 : index == 4095 ? 3 : 2;
            if (sparse && index == 64) { local = 0; mask[index / 8] &= (byte) ~(1 << (index % 8)); }
            packed[index / 4] |= (byte) (local << ((index % 4) * 2));
        }
        return new SectionPage(id, palette, 2, new Bytes(packed), sparse ? KnownMaskMode.BITSET : KnownMaskMode.FULL,
                sparse ? new Bytes(mask) : Bytes.EMPTY, Bytes.EMPTY, Bytes.EMPTY, null, List.of(), Bytes.EMPTY);
    }

    /** A separate logical cell/coverage oracle deliberately ignores storage page IDs and derived capture transport stamps. */
    private static String logicalFingerprint(SceneSnapshot snapshot) throws Exception {
        StringBuilder canonical = new StringBuilder();
        canonical.append(snapshot.epoch()).append('|').append(snapshot.roundId()).append('|').append(snapshot.gaps());
        snapshot.sections().entrySet().stream().sorted(Map.Entry.comparingByKey(SceneSnapshot.SECTION_ORDER)).forEach(entry -> {
            canonical.append('|').append(entry.getKey()).append(':').append(entry.getValue().assignment().coverage());
            for (int index = 0; index < 4096; index++) canonical.append(',').append(entry.getValue().cells().stateAt(index))
                    .append(entry.getValue().cells().knownAt(index) ? 'k' : 'u');
        });
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonical.toString().getBytes(StandardCharsets.UTF_8)));
    }
}
