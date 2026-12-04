package dev.expertpvp.replay.model;

import java.util.*;

/** Own EPRJ v1 immutable wire DTOs. No live game objects and no Minecraft dependency. */
public final class EprjModel {
    private EprjModel() { }
    public static final int HEADER_BYTES=64, FRAME_HEADER_BYTES=32, MAX_FRAME_BYTES=1_048_576;
    public static final int SCHEMA_FLAGS=1, MAX_FRAMES=1_000_000;
    public static final long MAX_FILE_BYTES=2_147_483_648L;
    /** Own optional metadata adapter; input/analytics observations never alter block geometry. */
    public static final String COMBAT_OBSERVATION_ADAPTER="expertpvp:combat_observation";
    public interface WireEnum { int id(); }
    public enum FrameType implements WireEnum {
        META(1),BLOCK_DICTIONARY(2),ENTITY_TYPE_DICTIONARY(3),EQUIPMENT_DICTIONARY(4),EPOCH_BEGIN(10),
        SECTION_PAGE(11),SECTION_STATE(12),BLOCK_EVENTS(13),SECTION_UNLOAD(14),ENTITY_EVENTS(20),
        COMBAT_EVENTS(21),VISUAL_EVENTS(22),MATCH_ROUND_EVENTS(30),USER_MARKERS(31),CHECKPOINT(40),
        GAP(41),FINAL_INDEX(50),FOOTER(51);
        private final int id; FrameType(int id){this.id=id;} public int id(){return id;}
    }
    public enum Coverage implements WireEnum {
        UNKNOWN(0),KNOWN(1),OUTSIDE_CAPTURE(2),UNRESOLVED_RESOURCE(3);
        private final int id; Coverage(int id){this.id=id;} public int id(){return id;}
    }
    public enum Provenance implements WireEnum {
        UNKNOWN(0),CLIENT_STATE(1),SERVER_EVENT(2),DERIVED(3),USER_MARKER(4),CLIENT_PREDICTION(5),SERVER_CONFIRMED(6),CLIENT_OBSERVED(7);
        private final int id; Provenance(int id){this.id=id;} public int id(){return id;}
    }
    public enum Quality implements WireEnum {
        UNKNOWN(0),PARTIAL(1),OBSERVED(2),CONFIRMED(3),ESTIMATED(4);
        private final int id; Quality(int id){this.id=id;} public int id(){return id;}
    }
    public enum Reason implements WireEnum {
        UNSPECIFIED(0),MATCH_START(1),ROUND_BOUNDARY(2),WORLD_CHANGE(3),DIMENSION_CHANGE(4),CHUNK_REPLACE(5),CHUNK_UNLOAD(6),
        TELEPORT(7),ORIGIN_RANGE(8),QUEUE_OVERFLOW(9),EVENT_OVERFLOW(10),IO_FAILED(11),QUOTA_REACHED(12),MANUAL(13),
        DISCONNECT(14),SUPERSEDED(15),END_UNOBSERVED(16),CANCELLED(17),RESOURCE_MISMATCH(18),MODULE_DISABLED(19);
        private final int id; Reason(int id){this.id=id;} public int id(){return id;}
    }
    public enum KnownMaskMode implements WireEnum {
        FULL(0),EMPTY(1),BITSET(2);private final int id; KnownMaskMode(int id){this.id=id;} public int id(){return id;}
    }
    /** Explicit semantic mapping checked against official 1.21.11 Pose API, never Enum.ordinal(). */
    public enum Pose implements WireEnum {
        STANDING(0),FALL_FLYING(1),SLEEPING(2),SWIMMING(3),SPIN_ATTACK(4),CROUCHING(5),LONG_JUMPING(6),DYING(7),
        CROAKING(8),USING_TONGUE(9),SITTING(10),ROARING(11),SNIFFING(12),EMERGING(13),DIGGING(14),SLIDING(15),SHOOTING(16),INHALING(17);
        private final int id; Pose(int id){this.id=id;} public int id(){return id;}
    }
    public enum UseAnimation implements WireEnum {
        NONE(0),EAT(1),DRINK(2),BLOCK(3),BOW(4),TRIDENT(5),CROSSBOW(6),SPYGLASS(7),TOOT_HORN(8),BRUSH(9),BUNDLE(10),SPEAR(11);
        private final int id; UseAnimation(int id){this.id=id;} public int id(){return id;}
    }
    public enum Hand implements WireEnum {
        NONE(0),MAIN(1),OFF(2);private final int id; Hand(int id){this.id=id;} public int id(){return id;}
    }
    public enum EquipmentSlot implements WireEnum {
        MAINHAND(0),OFFHAND(1),HEAD(2),CHEST(3),LEGS(4),FEET(5);
        private final int id; EquipmentSlot(int id){this.id=id;} public int id(){return id;}
    }
    public enum AnimationChannel implements WireEnum {
        SWING(1),WALK(2),HURT(3),DEATH(4),USE_ITEM(5);
        private final int id; AnimationChannel(int id){this.id=id;} public int id(){return id;}
    }
    public enum CombatType implements WireEnum {
        ATTACK_ATTEMPT(1),SWING_OBSERVED(2),DAMAGE_EVENT_OBSERVED(3),SELF_HEALTH(4),ABSORPTION_DELTA(5),DEATH_OBSERVED(6),TOTEM_OBSERVED(7),SERVER_PROFILE_EVENT(8);
        private final int id; CombatType(int id){this.id=id;} public int id(){return id;}
    }
    public enum DistanceFormula implements WireEnum {
        CENTER_3D(1),CENTER_HORIZONTAL(2),EYE_TO_OBSERVED_AABB(3);
        private final int id; DistanceFormula(int id){this.id=id;} public int id(){return id;}
    }
    public enum MatchSignal implements WireEnum {
        ACCEPTED(1),MATCH_START(2),ROUND_START(3),ROUND_END(4),MATCH_END(5),CANCEL(6),DISCONNECT(7),LEVEL_CHANGE(8),UNKNOWN(9),CONFLICT(10),MANUAL_START(11),MANUAL_END(12);
        private final int id; MatchSignal(int id){this.id=id;} public int id(){return id;}
    }
    public enum SignalSource implements WireEnum {
        UNKNOWN(0),SYSTEM(1),TITLE(2),SUBTITLE(3),ACTIONBAR(4),SCOREBOARD(5),MANUAL(6);
        private final int id; SignalSource(int id){this.id=id;} public int id(){return id;}
    }
    public enum Outcome implements WireEnum {
        UNKNOWN(0),WIN(1),LOSS(2),DRAW(3);private final int id; Outcome(int id){this.id=id;} public int id(){return id;}
    }
    public enum VisualScope implements WireEnum {
        TRACK(0),SECTION(1),EPOCH(2);private final int id; VisualScope(int id){this.id=id;} public int id(){return id;}
    }
    public enum GapScope implements WireEnum {
        ALL(0),EPOCH(1),SECTION(2),TRACK(3);private final int id; GapScope(int id){this.id=id;} public int id(){return id;}
    }
    public enum ProjectileKind implements WireEnum {
        ARROW(1),SPECTRAL_ARROW(2),TRIDENT(3),ENDER_PEARL(4),SNOWBALL(5),EGG(6),FIREBALL(7),SMALL_FIREBALL(8),DRAGON_FIREBALL(9),WIND_CHARGE(10),BREEZE_WIND_CHARGE(11);
        private final int id; ProjectileKind(int id){this.id=id;} public int id(){return id;}
    }
    public enum Fidelity implements WireEnum {
        MISSING_RESOURCE(0),RESOURCE_PACK_MISMATCH(1),UNSUPPORTED_ENTITY_TYPE(2),UNSUPPORTED_POSE(3),UNSUPPORTED_ANIMATION(4),
        UNSUPPORTED_COMPONENTS(5),APPROXIMATE_FLUID(6),MISSING_BLOCK_LIGHT(7),MISSING_SKY_LIGHT(8),MISSING_BIOME(9),
        APPROXIMATE_MATERIAL_ANIMATION(10),PARTIAL_COVERAGE(11),GAP_IN_HISTORY(12),UNKNOWN_ATTRIBUTION(13),
        UNSUPPORTED_BLOCK_ENTITY_VISUAL(14),BOUNDS_DEGRADED(15),MISSING_SKIN(16),UNKNOWN_EQUIPMENT(17),LOSSY_MODEL_ADAPTER(18),UNKNOWN_PROJECTILE_STYLE(19);
        private final int id; Fidelity(int id){this.id=id;} public int id(){return id;} public long bit(){return 1L<<id;}
    }
    public static final long FIDELITY_MASK=(1L<<20)-1;

    /** Byte contents are deeply immutable; copy-out does not expose the backing storage. */
    public static final class Bytes {
        public static final Bytes EMPTY=new Bytes(new byte[0]);
        private final byte[] data;
        public Bytes(byte[] bytes){data=Objects.requireNonNull(bytes).clone();}
        public int size(){return data.length;} public byte at(int index){return data[index];}
        public byte[] array(){return data.clone();}
        @Override public boolean equals(Object other){return other instanceof Bytes b&&Arrays.equals(data,b.data);}
        @Override public int hashCode(){return Arrays.hashCode(data);}
        @Override public String toString(){return HexFormat.of().formatHex(data);}
    }
    public record Header(UUID recordingId,long createdMillis,int protocolId,int requiredFlags){ }
    public record Stamp(long timeUs,long eventSeq,long clientTickSeq) implements Comparable<Stamp> {
        public Stamp {if(timeUs<0||eventSeq<0||clientTickSeq<0)throw new IllegalArgumentException("negative stamp");}
        @Override public int compareTo(Stamp other){int time=Long.compare(timeUs,other.timeUs);return time!=0?time:Long.compare(eventSeq,other.eventSeq);}
    }
    public record TrackRef(long trackId,long generation){ }
    public record SectionPos(int x,int y,int z){ }
    public record SectionRef(long epochId,SectionPos pos,long incarnationId){ }
    public record Position(int xQ,int yQ,int zQ){ }
    public record Rotation(int yaw,int pitch){ }
    public record BodyHead(int bodyYaw,int headYaw){ }
    public record Velocity(int xQ,int yQ,int zQ){ }
    public record Bounds(float minX,float minY,float minZ,float maxX,float maxY,float maxZ){ }
    public record Vector3(double x,double y,double z){ }
    public record AbsolutePose(double x,double y,double z,int yaw,int pitch,int bodyYaw,int headYaw){ }
    public interface Payload { }
    public interface Event { }
    public record Frame(long sequence,long baseTimeUs,FrameType type,boolean required,Payload payload){ }
    /** Only unknown OPTIONAL frames use type=null; stored bytes are CRC-checked, never inflated. */
    public record UnknownPayload(int rawTypeId,int codec,int declaredDecodedBytes,Bytes storedBytes) implements Payload { }
    public record TimedEvent(Stamp stamp,Event event){ }
    public record EventBatch(FrameType type,List<TimedEvent> events) implements Payload {
        public EventBatch {events=List.copyOf(events);}
    }
    public record Meta(String json) implements Payload { }
    public record BlockDefinition(int id,String key,Map<String,String> properties){public BlockDefinition{properties=Map.copyOf(properties);}}
    public record BlockDictionary(List<BlockDefinition> entries) implements Payload {public BlockDictionary{entries=List.copyOf(entries);}}
    public record TypeDefinition(int id,String typeKey,String adapterKey,int adapterVersion,long capabilityMask){ }
    public record TypeDictionary(List<TypeDefinition> entries) implements Payload {public TypeDictionary{entries=List.copyOf(entries);}}
    public record CustomModel(List<Float> floats,List<Boolean> flags,List<String> strings,List<Integer> colors){
        public CustomModel{floats=List.copyOf(floats);flags=List.copyOf(flags);strings=List.copyOf(strings);colors=List.copyOf(colors);}
    }
    public record Trim(String materialKey,String patternKey){ }
    public record EquipmentDescriptor(String itemKey,int count,Integer damage,Integer maxDamage,Integer dyeRgb,
                                      Trim trim,Boolean glint,String itemModel,CustomModel customModel){ }
    public record EquipmentDefinition(int id,EquipmentDescriptor descriptor){ }
    public record EquipmentDictionary(List<EquipmentDefinition> entries) implements Payload {public EquipmentDictionary{entries=List.copyOf(entries);}}
    public record BiomeData(List<String> palette,int bits,Bytes packed){public BiomeData{palette=List.copyOf(palette);}}
    public interface VisualData { }
    public record ProjectileVisual(ProjectileKind kind,Integer descriptorId,boolean foil,boolean tipped,Float shake) implements VisualData { }
    public record TntVisual(Long fuseRemainingUs,Integer blockStateId) implements VisualData { }
    public record CrystalVisual(boolean showsBottom,Vector3 beamOffset,Float rotationPhase) implements VisualData { }
    public record ItemVisual(int descriptorId,int count,int renderedCopies,int seed,float bobOffset,float spinPhase) implements VisualData { }
    public record OpaqueVisual(Bytes bytes) implements VisualData { }
    public record VisualAttachment(String adapterKey,int adapterVersion,VisualData data){ }
    public record SectionPage(long pageId,List<Integer> palette,int bits,Bytes packed,KnownMaskMode knownMode,Bytes knownMask,
                              Bytes blockLight,Bytes skyLight,BiomeData biome,List<VisualAttachment> attachments,Bytes digest){
        public SectionPage{palette=List.copyOf(palette);attachments=List.copyOf(attachments);}
    }
    public record SectionPages(List<SectionPage> pages) implements Payload {public SectionPages{pages=List.copyOf(pages);}}
    public record EpochBegin(long epochId,String dimensionKey,long originX,long originY,long originZ,Reason reason,Long roundId) implements Event { }
    public record SectionState(long epochId,SectionPos pos,long incarnationId,long pageId,long captureTimeUs,long captureSeq,
                               long coverageStart,Long coverageEnd,Coverage coverage,Reason reason,long fidelityMask) implements Event {
        public SectionRef ref(){return new SectionRef(epochId,pos,incarnationId);}
    }
    public record BlockChange(long epochId,SectionPos pos,long incarnationId,int localIndex,int beforeStateId,int afterStateId,
                              Provenance provenance,Long correlationId) implements Event {
        public SectionRef ref(){return new SectionRef(epochId,pos,incarnationId);}
    }
    public record SectionUnload(long epochId,SectionPos pos,long incarnationId,Reason reason) implements Event {
        public SectionRef ref(){return new SectionRef(epochId,pos,incarnationId);}
    }
    /** Null groups mean absent in SAMPLE, not a default value and not a read from the live entity. */
    public record EntityFields(Position position,Rotation rotation,BodyHead bodyHead,Velocity velocity,Pose pose,Integer visibility,
                               Bounds bounds,Float scale,Long ageUs,Long appearanceRef,Long fidelityMask){
        public static EntityFields empty(){return new EntityFields(null,null,null,null,null,null,null,null,null,null,null);}
    }
    public record EntitySpawn(TrackRef track,int typeId,long epochId,Integer networkId,UUID participantUuid,EntityFields fields) implements Event { }
    public record EntitySample(TrackRef track,EntityFields fields) implements Event { }
    public record EntityAppearance(TrackRef track,Map<EquipmentSlot,Integer> equipment) implements Event {public EntityAppearance{equipment=Map.copyOf(equipment);}}
    public record Animation(AnimationChannel channel,long startTimeUs,long durationUs,float phase,Hand hand,
                            Float amplitude,Float walkPhase,Long remainingUseUs,UseAnimation action){ }
    public record EntityAnimation(TrackRef track,Animation animation) implements Event { }
    public record EntityTeleport(TrackRef track,AbsolutePose pose) implements Event { }
    public record EntityDespawn(TrackRef track,Reason reason) implements Event { }
    public record CombatEvent(CombatType type,TrackRef actor,TrackRef target,Float damageAmount,Float health,Float maxHealth,
                              Float absorption,Float ownCooldown,Double observedDistance,DistanceFormula distanceFormula,Hand hand,
                              Provenance provenance,Quality quality,Long sourceEventSeq) implements Event { }
    public record VisualEvent(VisualScope scope,TrackRef track,SectionRef section,Long epochId,VisualAttachment attachment) implements Event { }
    public record Participant(UUID uuid,TrackRef track,String displayName){ }
    public record MatchRoundEvent(MatchSignal signal,UUID matchId,Long roundId,Long epochId,String profileId,int profileVersion,
                                  String ruleId,SignalSource source,float confidence,List<Participant> participants,Outcome outcome,Reason reason) implements Event {
        public MatchRoundEvent{participants=List.copyOf(participants);}
    }
    public record UserMarker(boolean remove,long markerId,long targetTimeUs,Long targetEventSeq,Long rangeEndUs,String note) implements Event { }
    public record GapEvent(GapScope scope,Long epochId,SectionRef section,TrackRef track,long startUs,Long endUs,
                           Long firstMissingSeq,Long lastMissingSeq,Reason reason,Quality quality) implements Event { }
    public record EntityState(EntitySpawn spawn,EntityFields fields,Map<EquipmentSlot,Integer> equipment,List<Animation> animations,
                              AbsolutePose absolutePose,long teleportEventSeq,Stamp lastStamp){
        public EntityState{equipment=Map.copyOf(equipment);animations=List.copyOf(animations);}
        public TrackRef track(){return spawn.track();} public long epochId(){return spawn.epochId();} public int typeId(){return spawn.typeId();}
    }
    public record Checkpoint(Stamp stamp,EpochBegin currentEpoch,Long roundId,List<SectionState> sections,List<EntityState> entities,
                             List<MatchRoundEvent> activeBoundaries,List<VisualEvent> activeVisuals,List<GapEvent> gaps) implements Payload {
        public Checkpoint{sections=List.copyOf(sections);entities=List.copyOf(entities);activeBoundaries=List.copyOf(activeBoundaries);activeVisuals=List.copyOf(activeVisuals);gaps=List.copyOf(gaps);}
        public long currentEpochId(){return currentEpoch.epochId();}
    }
    public record CheckpointIndex(long timeUs,long eventSeq,long frameOffset,long epochId){ }
    public record RoundRange(long roundId,long startUs,Long endUs){ }
    public record EpochRange(long epochId,long startUs,Long endUs){ }
    public record FinalIndex(List<CheckpointIndex> checkpoints,List<RoundRange> rounds,List<EpochRange> epochs) implements Payload {
        public FinalIndex{checkpoints=List.copyOf(checkpoints);rounds=List.copyOf(rounds);epochs=List.copyOf(epochs);}
    }
    public record Footer(long lastFrameSeq,Long lastEventSeq,long totalFrames,long totalEvents,long totalFileBytes,
                         Reason completionReason,Bytes prefixSha256) implements Payload { }
}
