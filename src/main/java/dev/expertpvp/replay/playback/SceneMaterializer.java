package dev.expertpvp.replay.playback;

import dev.expertpvp.replay.model.EprjModel.*;
import java.util.*;

/** Bounded deterministic event reducer. All input is immutable DTO; this class does no I/O. */
public final class SceneMaterializer {
    public record Limits(int sections,int tracks,int channels,int boundaries,int gaps,long managedBytes){
        public static final Limits DEFAULT=new Limits(512,256,256,128,1024,96L*1024*1024);
        public Limits{
            if(sections<1||sections>512||tracks<1||tracks>256||channels<1||channels>256||boundaries<1||boundaries>128
                ||gaps<1||gaps>1024||managedBytes<SectionCells.MANAGED_BYTES||managedBytes>96L*1024*1024)
                throw new IllegalArgumentException("Invalid materialization limits");
        }
    }
    @FunctionalInterface public interface PageResolver {SectionPage resolve(long pageId);}
    /** Return a canonical content page with an admitted id/digest; emit its definition before the checkpoint. */
    @FunctionalInterface public interface CheckpointPageFactory {SectionPage materialize(SceneSnapshot.Section section);}
    public record CheckpointExport(Checkpoint checkpoint,List<SectionPage> materializedPages){
        public CheckpointExport{materializedPages=List.copyOf(materializedPages);}
    }
    private final Limits limits;
    private final PageResolver pages;
    private final Map<SectionPos,SceneSnapshot.Section> sections=new TreeMap<>(SceneSnapshot.SECTION_ORDER);
    private final Map<SectionPos,SectionCells.Editor> sectionEdits=new HashMap<>();
    private final Map<TrackRef,EntityState> entities=new TreeMap<>(SceneSnapshot.TRACK_ORDER);
    private final List<MatchRoundEvent> boundaries=new ArrayList<>();
    private final Map<String,VisualEvent> visuals=new TreeMap<>();
    private final List<GapEvent> gaps=new ArrayList<>();
    private final Set<TrackRef> seenLifetimes=new HashSet<>();
    private static final int MAX_SEEN_LIFETIMES=65536;
    private EpochBegin epoch;
    private Long roundId;
    private Stamp cursor;
    private boolean failed;
    public SceneMaterializer(PageResolver pages){this(pages,Limits.DEFAULT);}
    public SceneMaterializer(PageResolver pages,Limits limits){this.pages=Objects.requireNonNull(pages);this.limits=Objects.requireNonNull(limits);}
    public void accept(TimedEvent item){
        requireHealthy();
        try{acceptInternal(item);}catch(RuntimeException ex){failed=true;throw ex;}
    }
    private void acceptInternal(TimedEvent item){
        Objects.requireNonNull(item);Stamp stamp=Objects.requireNonNull(item.stamp());Event event=Objects.requireNonNull(item.event());
        if(cursor!=null&&(stamp.timeUs()<cursor.timeUs()||stamp.eventSeq()<=cursor.eventSeq()||stamp.clientTickSeq()<cursor.clientTickSeq()))
            throw invalid("Nonmonotonic event ordering");
        if(event instanceof EpochBegin begin)beginEpoch(begin);
        else if(event instanceof SectionState state)assign(state,stamp);
        else if(event instanceof BlockChange change)block(change);
        else if(event instanceof SectionUnload unload)unload(unload);
        else if(event instanceof EntitySpawn spawn)spawn(spawn,stamp);
        else if(event instanceof EntitySample sample)sample(sample,stamp);
        else if(event instanceof EntityAppearance appearance)appearance(appearance,stamp);
        else if(event instanceof EntityAnimation animation)animation(animation,stamp);
        else if(event instanceof EntityTeleport teleport)teleport(teleport,stamp);
        else if(event instanceof EntityDespawn despawn){requireTrack(despawn.track());entities.remove(despawn.track());removeTrackVisuals(despawn.track());}
        else if(event instanceof MatchRoundEvent boundary){
            if(boundaries.size()>=limits.boundaries)throw budget("Boundary cap");
            boundaries.add(boundary);if(boundary.roundId()!=null)roundId=boundary.roundId();
        }
        else if(event instanceof VisualEvent visual)visual(visual);
        else if(event instanceof GapEvent gap)gap(gap,stamp);
        else if(!(event instanceof CombatEvent)&&!(event instanceof UserMarker))throw invalid("Unknown scene event");
        cursor=stamp;checkBudget(0);
    }
    private void beginEpoch(EpochBegin next){
        if(next.epochId()<=0||epoch!=null&&next.epochId()<=epoch.epochId())throw invalid("Epoch id did not increase");
        epoch=next;roundId=next.roundId();sections.clear();sectionEdits.clear();entities.clear();visuals.clear();
        // Match boundaries and quality history can span dimension/arena epochs.
    }
    private void assign(SectionState state,Stamp stamp){
        requireEpoch(state.epochId());
        if(state.incarnationId()<=0||state.pageId()<=0||state.captureTimeUs()<0||state.captureSeq()<0||state.coverageStart()<0
            ||state.coverageEnd()!=null&&state.coverageEnd()<state.coverageStart())throw invalid("Invalid section interval");
        if(state.captureTimeUs()>stamp.timeUs()||state.captureSeq()>stamp.eventSeq())throw invalid("Section references future capture");
        if(state.coverage()==Coverage.KNOWN&&(stamp.timeUs()<state.coverageStart()||state.coverageEnd()!=null&&stamp.timeUs()>=state.coverageEnd()))
            throw invalid("Known section outside coverage interval");
        SceneSnapshot.Section old=sections.get(state.pos());
        if(old!=null&&state.incarnationId()<old.assignment().incarnationId())throw invalid("Stale section incarnation");
        if(old!=null&&state.incarnationId()==old.assignment().incarnationId()
            &&(state.captureTimeUs()<old.assignment().captureTimeUs()||state.captureSeq()<old.assignment().captureSeq()))throw invalid("Stale section capture");
        if(old==null&&sections.size()>=limits.sections)throw budget("Resident section cap");
        SectionPage page=pages.resolve(state.pageId());if(page==null)throw invalid("Missing section page");
        if(page.pageId()!=state.pageId())throw invalid("Page resolver returned a different id");
        checkBudget(SectionCells.MANAGED_BYTES+pageBytes(page));
        SectionCells cells=decode(page);
        sectionEdits.remove(state.pos());
        sections.put(state.pos(),new SceneSnapshot.Section(state,page,cells,false));
    }
    private void block(BlockChange change){
        requireEpoch(change.epochId());SceneSnapshot.Section section=requireSection(change.ref());
        SectionCells.Editor editor=sectionEdits.get(change.pos());
        if(editor==null){checkBudget(SectionCells.MANAGED_BYTES);editor=section.cells().edit();sectionEdits.put(change.pos(),editor);}
        int current=editor.stateAt(change.localIndex());
        // A successful observed change can establish this cell after a gap, without filling its neighbours.
        editor.change(change.localIndex(),current==0?0:change.beforeStateId(),change.afterStateId());
    }
    private void unload(SectionUnload unload){requireEpoch(unload.epochId());requireSection(unload.ref());sectionEdits.remove(unload.pos());sections.remove(unload.pos());}
    private void spawn(EntitySpawn spawn,Stamp stamp){
        requireEpoch(spawn.epochId());checkTrackRef(spawn.track());
        if(entities.size()>=limits.tracks)throw budget("Resident track cap");
        if(seenLifetimes.size()>=MAX_SEEN_LIFETIMES)throw budget("Track history validation cap");
        if(!seenLifetimes.add(spawn.track()))throw invalid("Spawn reused track generation");
        for(TrackRef track:entities.keySet())if(track.trackId()==spawn.track().trackId())throw invalid("Conflicting live track generations");
        validateSpawn(spawn);
        entities.put(spawn.track(),new EntityState(spawn,spawn.fields(),Map.of(),List.of(),null,0,stamp));
    }
    private void sample(EntitySample sample,Stamp stamp){
        EntityState old=requireTrack(sample.track());validateFields(sample.fields());
        // An absolute teleport pose remains authoritative until a later position sample explicitly replaces it.
        AbsolutePose absolute=sample.fields().position()==null?old.absolutePose():null;
        EntityFields fields=merge(old.fields(),sample.fields());
        if(absolute!=null){
            Rotation r=sample.fields().rotation();BodyHead h=sample.fields().bodyHead();
            absolute=new AbsolutePose(absolute.x(),absolute.y(),absolute.z(),r==null?absolute.yaw():r.yaw(),r==null?absolute.pitch():r.pitch(),
                h==null?absolute.bodyYaw():h.bodyYaw(),h==null?absolute.headYaw():h.headYaw());
        }
        entities.put(sample.track(),new EntityState(old.spawn(),fields,old.equipment(),old.animations(),absolute,old.teleportEventSeq(),stamp));
    }
    private void appearance(EntityAppearance update,Stamp stamp){
        EntityState old=requireTrack(update.track());
        if(update.equipment().size()>6||update.equipment().values().stream().anyMatch(v->v<0||v>65535))throw invalid("Invalid equipment references");
        // An appearance record is a complete six-slot visual snapshot; absent slots are empty/unknown per descriptor policy.
        Map<EquipmentSlot,Integer> nonempty=new EnumMap<>(EquipmentSlot.class);
        update.equipment().forEach((slot,id)->{if(id!=0)nonempty.put(slot,id);});
        entities.put(update.track(),new EntityState(old.spawn(),old.fields(),nonempty,old.animations(),old.absolutePose(),old.teleportEventSeq(),stamp));
    }
    private void animation(EntityAnimation update,Stamp stamp){
        EntityState old=requireTrack(update.track());Animation next=update.animation();
        validateAnimation(next,stamp);
        List<Animation> channels=new ArrayList<>(old.animations());channels.removeIf(a->a.channel()==next.channel());channels.add(next);
        channels.sort(Comparator.comparingInt(a->a.channel().id()));
        entities.put(update.track(),new EntityState(old.spawn(),old.fields(),old.equipment(),channels,old.absolutePose(),old.teleportEventSeq(),stamp));
    }
    private void teleport(EntityTeleport teleport,Stamp stamp){
        EntityState old=requireTrack(teleport.track());AbsolutePose pose=teleport.pose();
        validateAbsolute(pose);
        EntityFields previous=old.fields();
        EntityFields fields=new EntityFields(null,new Rotation(pose.yaw(),pose.pitch()),new BodyHead(pose.bodyYaw(),pose.headYaw()),previous.velocity(),
            previous.pose(),previous.visibility(),previous.bounds(),previous.scale(),previous.ageUs(),previous.appearanceRef(),previous.fidelityMask());
        entities.put(teleport.track(),new EntityState(old.spawn(),fields,old.equipment(),old.animations(),pose,stamp.eventSeq(),stamp));
    }
    private void visual(VisualEvent visual){
        if(visual.scope()==VisualScope.TRACK)requireTrack(Objects.requireNonNull(visual.track()));
        else if(visual.scope()==VisualScope.SECTION)requireSection(Objects.requireNonNull(visual.section()));
        else requireEpoch(Objects.requireNonNull(visual.epochId()));
        String key=visualKey(visual);
        if(!visuals.containsKey(key)&&visuals.size()>=limits.channels)throw budget("Visual channel cap");
        visuals.put(key,visual);
    }
    private void gap(GapEvent gap,Stamp stamp){
        if(gap.startUs()<0||gap.startUs()>stamp.timeUs()||gap.endUs()!=null&&gap.endUs()<gap.startUs())throw invalid("Invalid gap interval");
        if(gaps.size()>=limits.gaps)throw budget("Quality gap cap");
        if(gap.scope()==GapScope.SECTION)requireSection(Objects.requireNonNull(gap.section()));
        if(gap.scope()==GapScope.TRACK)requireTrack(Objects.requireNonNull(gap.track()));
        if(gap.scope()==GapScope.EPOCH)requireEpoch(Objects.requireNonNull(gap.epochId()));
        gaps.add(gap);
        for(var entry:new ArrayList<>(sections.entrySet())){
            SceneSnapshot.Section section=entry.getValue();
            if(affects(gap,section.assignment().ref())){
                SectionState old=section.assignment();
                SectionState unknown=new SectionState(old.epochId(),old.pos(),old.incarnationId(),old.pageId(),old.captureTimeUs(),old.captureSeq(),
                    old.coverageStart(),old.coverageEnd(),Coverage.UNKNOWN,gap.reason(),old.fidelityMask()|Fidelity.GAP_IN_HISTORY.bit());
                sectionEdits.remove(entry.getKey());
                sections.put(entry.getKey(),new SceneSnapshot.Section(unknown,section.sourcePage(),SectionCells.unknown(),true));
            }
        }
        for(var entry:new ArrayList<>(entities.entrySet()))if(affects(gap,entry.getValue().epochId(),entry.getKey())){
            EntityState old=entry.getValue();EntityFields f=old.fields();
            EntityFields unknown=new EntityFields(null,null,null,null,f.pose(),f.visibility(),f.bounds(),f.scale(),f.ageUs(),f.appearanceRef(),
                (f.fidelityMask()==null?0:f.fidelityMask())|Fidelity.GAP_IN_HISTORY.bit());
            entities.put(entry.getKey(),new EntityState(old.spawn(),unknown,old.equipment(),old.animations(),null,old.teleportEventSeq(),stamp));
        }
    }
    public SceneSnapshot snapshot(){return snapshotAt(cursor==null?new Stamp(0,0,0):cursor);}
    public SceneSnapshot snapshotAt(Stamp target){
        requireHealthy();
        if(cursor!=null&&target.compareTo(cursor)<0)throw invalid("Materializer cannot rewind; restore an earlier checkpoint");
        publishSectionEdits();
        Stamp selected=new Stamp(target.timeUs(),target.eventSeq(),cursor==null?0:cursor.clientTickSeq());
        return new SceneSnapshot(selected,epoch,roundId,sections,entities,boundaries,new ArrayList<>(visuals.values()),gaps,estimatedBytes());
    }
    public void restore(Checkpoint checkpoint){
        try{restoreInternal(checkpoint);}catch(RuntimeException ex){failed=true;throw ex;}
    }
    private void restoreInternal(Checkpoint checkpoint){
        Objects.requireNonNull(checkpoint);clear();
        epoch=Objects.requireNonNull(checkpoint.currentEpoch());roundId=checkpoint.roundId();cursor=checkpoint.stamp();
        if(epoch.epochId()<=0)throw invalid("Invalid checkpoint epoch");
        if(checkpoint.sections().size()>limits.sections||checkpoint.entities().size()>limits.tracks||checkpoint.activeBoundaries().size()>limits.boundaries
            ||checkpoint.activeVisuals().size()>limits.channels||checkpoint.gaps().size()>limits.gaps)throw budget("Checkpoint resident cap");
        for(SectionState state:checkpoint.sections()){
            if(sections.containsKey(state.pos()))throw invalid("Duplicate checkpoint section");assign(state,cursor);
        }
        for(EntityState entity:checkpoint.entities()){
            requireEpoch(entity.epochId());checkTrackRef(entity.track());validateSpawn(entity.spawn());validateFields(entity.fields());
            if(entity.lastStamp().compareTo(cursor)>0||entity.lastStamp().eventSeq()>cursor.eventSeq()||entity.lastStamp().clientTickSeq()>cursor.clientTickSeq()
                ||entity.teleportEventSeq()<0||entity.teleportEventSeq()>cursor.eventSeq())throw invalid("Future checkpoint entity");
            for(TrackRef ref:entities.keySet())if(ref.trackId()==entity.track().trackId())throw invalid("Duplicate checkpoint track id");
            var equipment=new EnumMap<EquipmentSlot,Integer>(EquipmentSlot.class);
            entity.equipment().forEach((slot,id)->{if(id<0||id>65535)throw invalid("Invalid equipment reference");if(id!=0)equipment.put(slot,id);});
            var animations=new ArrayList<>(entity.animations());var channels=new HashSet<AnimationChannel>();
            for(Animation a:animations){validateAnimation(a,cursor);if(!channels.add(a.channel()))throw invalid("Duplicate checkpoint animation channel");}
            animations.sort(Comparator.comparingInt(a->a.channel().id()));
            EntityState normalized=new EntityState(entity.spawn(),entity.fields(),equipment,animations,entity.absolutePose(),entity.teleportEventSeq(),entity.lastStamp());
            if(entities.putIfAbsent(entity.track(),normalized)!=null)throw invalid("Duplicate checkpoint entity");
            seenLifetimes.add(entity.track());if(entity.absolutePose()!=null)validateAbsolute(entity.absolutePose());
        }
        boundaries.addAll(checkpoint.activeBoundaries());
        for(VisualEvent event:checkpoint.activeVisuals())visual(event);
        for(var gap:checkpoint.gaps()){
            if(gap.startUs()<0||gap.startUs()>cursor.timeUs()||gap.endUs()!=null&&gap.endUs()<gap.startUs())throw invalid("Invalid checkpoint gap interval");
            gaps.add(gap);
        }
        // A checkpoint cannot erase an earlier quality gap by referring to the pre-gap known root.
        for(var entry:new ArrayList<>(sections.entrySet())){
            var section=entry.getValue();var state=section.assignment();
            for(var gap:gaps)if(affects(gap,state.ref())&&gap.startUs()<=cursor.timeUs()&&state.coverage()==Coverage.KNOWN){
                boolean recaptured=state.captureTimeUs()>gap.startUs()&&(gap.endUs()==null||state.captureTimeUs()>=gap.endUs())
                    &&state.coverageStart()>=state.captureTimeUs();
                if(!recaptured){
                    var unknown=new SectionState(state.epochId(),state.pos(),state.incarnationId(),state.pageId(),state.captureTimeUs(),state.captureSeq(),
                        state.coverageStart(),state.coverageEnd(),Coverage.UNKNOWN,gap.reason(),state.fidelityMask()|Fidelity.GAP_IN_HISTORY.bit());
                    sections.put(entry.getKey(),new SceneSnapshot.Section(unknown,section.sourcePage(),SectionCells.unknown(),true));break;
                }
            }
        }
        for(var entry:new ArrayList<>(entities.entrySet()))for(var gap:gaps){
            EntityState old=entry.getValue();
            if(affects(gap,old.epochId(),entry.getKey())&&gap.startUs()<=cursor.timeUs()&&old.lastStamp().timeUs()<=gap.startUs()){
                EntityFields f=old.fields();var unknown=new EntityFields(null,null,null,null,f.pose(),f.visibility(),f.bounds(),f.scale(),f.ageUs(),f.appearanceRef(),
                    (f.fidelityMask()==null?0:f.fidelityMask())|Fidelity.GAP_IN_HISTORY.bit());
                entities.put(entry.getKey(),new EntityState(old.spawn(),unknown,old.equipment(),old.animations(),null,old.teleportEventSeq(),cursor));break;
            }
        }
        checkBudget(0);
    }
    public CheckpointExport exportCheckpoint(CheckpointPageFactory factory){
        requireHealthy();
        if(epoch==null||cursor==null)throw invalid("Checkpoint requires an epoch and event cursor");
        publishSectionEdits();
        List<SectionPage> created=new ArrayList<>();List<SectionState> assignments=new ArrayList<>();
        for(SceneSnapshot.Section section:sections.values()){
            SectionState state=section.assignment();
            if(section.dirty()){
                SectionPage page=Objects.requireNonNull(factory.materialize(section));
                if(!decode(page).equals(section.cells()))throw invalid("Checkpoint page factory changed cell content");
                if(!page.blockLight().equals(section.sourcePage().blockLight())||!page.skyLight().equals(section.sourcePage().skyLight())
                    ||!Objects.equals(page.biome(),section.sourcePage().biome())||!page.attachments().equals(section.sourcePage().attachments()))
                    throw invalid("Checkpoint page factory changed visual metadata");
                created.add(page);state=new SectionState(state.epochId(),state.pos(),state.incarnationId(),page.pageId(),cursor.timeUs(),cursor.eventSeq(),
                    state.coverageStart(),state.coverageEnd(),state.coverage(),state.reason(),state.fidelityMask());
            }
            assignments.add(state);
        }
        return new CheckpointExport(new Checkpoint(cursor,epoch,roundId,assignments,new ArrayList<>(entities.values()),boundaries,
            new ArrayList<>(visuals.values()),gaps),created);
    }
    /** Pack a derived content page. The caller assigns/deduplicates its id and computes the wire digest. */
    public static SectionPage packPage(SceneSnapshot.Section section,long newPageId){
        int[] ids=section.cells().copyStateIds();SortedSet<Integer> unique=new TreeSet<>();for(int state:ids)unique.add(state);
        List<Integer> palette=List.copyOf(unique);Map<Integer,Integer> localIds=new HashMap<>();for(int i=0;i<palette.size();i++)localIds.put(palette.get(i),i);
        int bits=palette.size()==1?0:32-Integer.numberOfLeadingZeros(palette.size()-1);byte[] packed=new byte[(SectionCells.COUNT*bits+7)/8];
        for(int i=0;i<ids.length;i++){
            int local=localIds.get(ids[i]);
            for(int bit=0;bit<bits;bit++)if((local&(1<<bit))!=0){int offset=i*bits+bit;packed[offset>>>3]|=(byte)(1<<(offset&7));}
        }
        byte[] known=section.cells().knownMask();boolean full=true,empty=true;
        for(byte b:known){full&=b==(byte)255;empty&=b==0;}
        KnownMaskMode mode=full?KnownMaskMode.FULL:empty?KnownMaskMode.EMPTY:KnownMaskMode.BITSET;
        SectionPage source=section.sourcePage();
        if(empty)return new SectionPage(newPageId,List.of(),0,Bytes.EMPTY,mode,Bytes.EMPTY,source.blockLight(),source.skyLight(),source.biome(),source.attachments(),Bytes.EMPTY);
        return new SectionPage(newPageId,palette,bits,new Bytes(packed),mode,mode==KnownMaskMode.BITSET?new Bytes(known):Bytes.EMPTY,
            source.blockLight(),source.skyLight(),source.biome(),source.attachments(),Bytes.EMPTY);
    }
    public static SectionCells decode(SectionPage page){
        if(page.knownMode()==KnownMaskMode.EMPTY){
            if(!page.palette().isEmpty()||page.bits()!=0||page.packed().size()!=0||page.knownMask().size()!=0)throw invalid("Noncanonical empty section page");
            return SectionCells.unknown();
        }
        byte[] mask;
        if(page.knownMode()==KnownMaskMode.BITSET)mask=page.knownMask().array();
        else{mask=new byte[SectionCells.KNOWN_MASK_BYTES];if(page.knownMode()==KnownMaskMode.FULL)Arrays.fill(mask,(byte)255);}
        return SectionCells.unpack(page.palette().stream().mapToInt(Integer::intValue).toArray(),page.bits(),page.packed().array(),mask);
    }
    private void clear(){sections.clear();sectionEdits.clear();entities.clear();boundaries.clear();visuals.clear();gaps.clear();seenLifetimes.clear();epoch=null;roundId=null;cursor=null;failed=false;}
    private void publishSectionEdits(){
        for(var entry:sectionEdits.entrySet()){
            SceneSnapshot.Section section=sections.get(entry.getKey());
            if(section==null)throw new IllegalStateException("Pending edit lost its section");
            SectionCells cells=entry.getValue().finish();
            if(cells!=section.cells())sections.put(entry.getKey(),new SceneSnapshot.Section(section.assignment(),section.sourcePage(),cells,true));
        }
        sectionEdits.clear();
    }
    int pendingSectionCopyCount(){return sectionEdits.size();}
    private void requireHealthy(){if(failed)throw new IllegalStateException("Rejected candidate scene must be discarded or restored");}
    private void requireEpoch(long epochId){if(epoch==null||epoch.epochId()!=epochId)throw invalid("Unknown or stale epoch");}
    private SceneSnapshot.Section requireSection(SectionRef ref){
        requireEpoch(ref.epochId());SceneSnapshot.Section section=sections.get(ref.pos());
        if(section==null||section.assignment().incarnationId()!=ref.incarnationId())throw invalid("Unknown or stale section incarnation");return section;
    }
    private EntityState requireTrack(TrackRef track){EntityState state=entities.get(track);if(state==null)throw invalid("Unknown or expired entity generation");return state;}
    private void removeTrackVisuals(TrackRef track){visuals.values().removeIf(v->track.equals(v.track()));}
    private static void checkTrackRef(TrackRef track){if(track==null||track.trackId()<=0||track.generation()<0)throw invalid("Invalid track identity");}
    static EntityFields merge(EntityFields a,EntityFields b){
        return new EntityFields(b.position()==null?a.position():b.position(),b.rotation()==null?a.rotation():b.rotation(),b.bodyHead()==null?a.bodyHead():b.bodyHead(),
            b.velocity()==null?a.velocity():b.velocity(),b.pose()==null?a.pose():b.pose(),b.visibility()==null?a.visibility():b.visibility(),b.bounds()==null?a.bounds():b.bounds(),
            b.scale()==null?a.scale():b.scale(),b.ageUs()==null?a.ageUs():b.ageUs(),b.appearanceRef()==null?a.appearanceRef():b.appearanceRef(),b.fidelityMask()==null?a.fidelityMask():b.fidelityMask());
    }
    private static boolean affects(GapEvent gap,SectionRef section){return gap.scope()==GapScope.ALL||gap.scope()==GapScope.EPOCH&&Objects.equals(gap.epochId(),section.epochId())
        ||gap.scope()==GapScope.SECTION&&Objects.equals(gap.section(),section);}
    private static boolean affects(GapEvent gap,long epoch,TrackRef track){return gap.scope()==GapScope.ALL||gap.scope()==GapScope.EPOCH&&Objects.equals(gap.epochId(),epoch)
        ||gap.scope()==GapScope.TRACK&&Objects.equals(gap.track(),track);}
    private static String visualKey(VisualEvent v){return v.scope().id()+"/"+v.track()+"/"+v.section()+"/"+v.epochId()+"/"+v.attachment().adapterKey();}
    private static void validateAbsolute(AbsolutePose p){
        ReplayMath.requireFinite(p.x());ReplayMath.requireFinite(p.y());ReplayMath.requireFinite(p.z());
        ReplayMath.yawDegrees(p.yaw());ReplayMath.pitchDegrees(p.pitch());ReplayMath.yawDegrees(p.bodyYaw());ReplayMath.yawDegrees(p.headYaw());
    }
    private static void validateSpawn(EntitySpawn spawn){
        validateFields(spawn.fields());
        if(spawn.typeId()<1||spawn.typeId()>4096||spawn.fields().position()==null||spawn.fields().rotation()==null||spawn.fields().bodyHead()==null)
            throw invalid("Spawn requires known position/orientation/body-head groups");
    }
    private static void validateAnimation(Animation animation,Stamp stamp){
        if(animation.channel()==null||animation.hand()==null||animation.startTimeUs()<0||animation.startTimeUs()>stamp.timeUs()||animation.durationUs()<0
            ||!Float.isFinite(animation.phase())||animation.phase()<0||animation.phase()>1
            ||animation.amplitude()!=null&&(!Float.isFinite(animation.amplitude())||animation.amplitude()<0||animation.amplitude()>64)
            ||animation.walkPhase()!=null&&(!Float.isFinite(animation.walkPhase())||animation.walkPhase()<0||animation.walkPhase()>1)
            ||animation.remainingUseUs()!=null&&animation.remainingUseUs()<0)throw invalid("Invalid animation");
        if(animation.channel()!=AnimationChannel.WALK&&(animation.amplitude()!=null||animation.walkPhase()!=null)
            ||animation.channel()!=AnimationChannel.USE_ITEM&&(animation.remainingUseUs()!=null||animation.action()!=null))throw invalid("Animation auxiliary fields disagree with channel");
    }
    private static void validateFields(EntityFields f){
        Objects.requireNonNull(f);
        if(f.rotation()!=null){ReplayMath.yawDegrees(f.rotation().yaw());ReplayMath.pitchDegrees(f.rotation().pitch());}
        if(f.bodyHead()!=null){ReplayMath.yawDegrees(f.bodyHead().bodyYaw());ReplayMath.yawDegrees(f.bodyHead().headYaw());}
        if(f.scale()!=null&&(!Float.isFinite(f.scale())||f.scale()<=0||f.scale()>64))throw invalid("Invalid entity scale");
        if(f.ageUs()!=null&&f.ageUs()<0)throw invalid("Negative entity age");
        if(f.bounds()!=null){var b=f.bounds();for(float v:new float[]{b.minX(),b.minY(),b.minZ(),b.maxX(),b.maxY(),b.maxZ()})if(!Float.isFinite(v))throw invalid("Nonfinite bounds");
            if(b.minX()>b.maxX()||b.minY()>b.maxY()||b.minZ()>b.maxZ()||b.maxX()-b.minX()>64||b.maxY()-b.minY()>64||b.maxZ()-b.minZ()>64)throw invalid("Invalid bounds extent");}
        if(f.visibility()!=null&&(f.visibility()&~15)!=0||f.fidelityMask()!=null&&(f.fidelityMask()&~dev.expertpvp.replay.model.EprjModel.FIDELITY_MASK)!=0
            ||f.appearanceRef()!=null&&(f.appearanceRef()<0||f.appearanceRef()>65535))throw invalid("Invalid entity mask/reference");
    }
    private long estimatedBytes(){
        long bytes=entities.size()*768L+boundaries.size()*512L+gaps.size()*128L+seenLifetimes.size()*24L
            +sectionEdits.size()*(long)SectionCells.MANAGED_BYTES;
        Set<Long> pagesSeen=new HashSet<>();
        for(SceneSnapshot.Section section:sections.values()){
            bytes+=SectionCells.MANAGED_BYTES+128;if(pagesSeen.add(section.sourcePage().pageId()))bytes+=pageBytes(section.sourcePage());
        }
        for(VisualEvent event:visuals.values())bytes+=256+visualBytes(event.attachment());
        return bytes;
    }
    private static long pageBytes(SectionPage p){
        long size=128+p.palette().size()*4L+p.packed().size()+p.knownMask().size()+p.blockLight().size()+p.skyLight().size()+p.digest().size();
        if(p.biome()!=null){size+=p.biome().packed().size();for(String key:p.biome().palette())size+=key.length()*3L;}
        for(var attachment:p.attachments())size+=visualBytes(attachment);return size;
    }
    private static long visualBytes(VisualAttachment attachment){return 128+attachment.adapterKey().length()*3L+(attachment.data() instanceof OpaqueVisual opaque?opaque.bytes().size():128);}
    private void checkBudget(long transientBytes){if(estimatedBytes()>limits.managedBytes-transientBytes)throw budget("Managed scene budget");}
    private static IllegalArgumentException invalid(String message){return new IllegalArgumentException(message);}
    private static IllegalStateException budget(String message){return new IllegalStateException(message);}
}
