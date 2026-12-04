package dev.expertpvp.replay.storage;

import dev.expertpvp.replay.model.EprjModel.*;
import java.util.*;

/** Streaming structural/identity/reference validation shared by reader and writer. No payload history retention. */
public final class EprjSemanticValidator implements AutoCloseable {
    /** Ordered keys keep replay-chosen scopes logarithmic even when their record hashes collide. */
    private static final Comparator<SectionRef> SECTION_REF_ORDER=Comparator.comparingLong(SectionRef::epochId)
        .thenComparingInt(ref->ref.pos().x()).thenComparingInt(ref->ref.pos().y()).thenComparingInt(ref->ref.pos().z())
        .thenComparingLong(SectionRef::incarnationId);
    /** The original per-gap conjunction is exactly represented by these maximum interval boundaries. */
    private static final class GapConstraint {
        private long latestStartUs,latestEndUs;
        GapConstraint(GapEvent gap){latestStartUs=gap.startUs();latestEndUs=gap.endUs()==null?-1:gap.endUs();}
        void include(GapEvent gap){latestStartUs=Math.max(latestStartUs,gap.startUs());if(gap.endUs()!=null)latestEndUs=Math.max(latestEndUs,gap.endUs());}
        boolean allows(SectionState state){return state.captureTimeUs()>latestStartUs&&state.captureTimeUs()>=latestEndUs
            &&state.coverageStart()>=state.captureTimeUs();}
    }
    private final EprjLimits limits;
    private final EprjCompactIndex.Ledger ledger;
    private final EprjCompactIndex frames;
    private final EprjCompactIndex.LongRows pages,epochs,tracks,checkpoints;
    private BitSet blocks=new BitSet(65536),types=new BitSet(4097),equipment=new BitSet(65536);
    private Map<SectionPos,SectionRef> activeSections=new HashMap<>();
    private Set<SectionRef> sectionHistory=new HashSet<>();
    private Map<TrackRef,Long> activeTracks=new HashMap<>();
    private Set<SectionRef> unknownSections=new HashSet<>();
    private Set<TrackRef> unknownSpatial=new HashSet<>();
    private List<GapEvent> observedGaps=new ArrayList<>();
    private Map<Long,GapConstraint> epochGapConstraints=new TreeMap<>();
    private Map<SectionRef,GapConstraint> sectionGapConstraints=new TreeMap<>(SECTION_REF_ORDER);
    private GapConstraint allGapConstraint;
    private EpochBegin epochBody;
    private long currentEpoch,eventCount,lastTimeUs,lastTickSeq,lastFrameBase,lastBlockId,lastTypeId,lastEquipmentId;
    private Long lastEventSeq;
    private int indexCheckpointCount;
    private boolean indexPhase,footer,closed;
    public EprjSemanticValidator(EprjLimits limits,ByteBudget budget)throws EprjException{
        this.limits=Objects.requireNonNull(limits);ledger=new EprjCompactIndex.Ledger(Objects.requireNonNull(budget),limits.indexBytes());
        try{ledger.reserve(192*1024);frames=new EprjCompactIndex(ledger);pages=new EprjCompactIndex.LongRows(ledger);epochs=new EprjCompactIndex.LongRows(ledger);
            tracks=new EprjCompactIndex.LongRows(ledger);checkpoints=new EprjCompactIndex.LongRows(ledger);}
        catch(EprjException ex){ledger.close();throw ex;}
    }
    public int frameCount(){return frames.size();}public long eventCount(){return eventCount;}
    public Long lastEventSeq(){return lastEventSeq;}public long lastTimeUs(){return lastTimeUs;}
    public EprjCompactIndex frames(){return frames;}public boolean complete(){return footer;}
    public CheckpointIndex lastGoodCheckpoint(){int n=checkpoints.size()-1;return n<0?null:checkpoint(n);}
    public List<CheckpointIndex> checkpointLocators(){return Collections.unmodifiableList(new AbstractList<>(){
        public int size(){return checkpoints.size();}public CheckpointIndex get(int n){return checkpoint(n);}
    });}
    private CheckpointIndex checkpoint(int n){return new CheckpointIndex(checkpoints.get(n,1),checkpoints.get(n,2),checkpoints.get(n,0),checkpoints.get(n,3));}
    int[] pageLocator(long id)throws EprjException{int found=pages.find(id);require(found>=0,"Unknown page id");return new int[]{(int)pages.get(found,1),(int)pages.get(found,2)};}
    public void accept(Frame frame,long offset,int encodedLength)throws EprjException{accept(frame,offset,encodedLength,frame.type()==null?0:frame.type().id(),0);}
    void accept(Frame frame,long offset,int encodedLength,int rawType,int crc)throws EprjException{
        require(!closed&&!footer,"Data after footer or close");
        if(frameCount()>=limits.maxFrames())throw new EprjException("FRAME_COUNT","Frame count cap");
        require(frame.sequence()==frameCount(),"Frame sequence is not contiguous");require(offset>=64&&encodedLength>=32,"Invalid frame location");
        require(frame.baseTimeUs()>=lastFrameBase,"Frame base time moved backwards");
        require(frameCount()!=0||offset==64,"First frame must immediately follow header");
        if(frameCount()>0){var previous=frames.get(frameCount()-1);require(offset==previous.offset()+previous.encodedLength(),"Noncontiguous frame offsets");}
        require(frameCount()!=0||frame.type()==FrameType.META,"META must be the first frame");
        require(frameCount()==0||frame.type()!=FrameType.META,"Duplicate META");
        require(!indexPhase||frame.type()==FrameType.FINAL_INDEX||frame.type()==FrameType.FOOTER,"Data after FINAL_INDEX");
        Payload payload=frame.payload();
        if(payload instanceof BlockDictionary dictionary)for(BlockDefinition definition:dictionary.entries()){
            require(definition.id()>lastBlockId&&definition.id()<=65535,"Block dictionary redefinition/order");
            if(lastBlockId==0)require(definition.id()==1,"First block must be AIR id1");blocks.set(definition.id());lastBlockId=definition.id();
        }
        else if(payload instanceof TypeDictionary dictionary)for(TypeDefinition definition:dictionary.entries()){
            require(definition.id()>lastTypeId&&definition.id()<=4096,"Type dictionary redefinition/order");types.set(definition.id());lastTypeId=definition.id();
        }
        else if(payload instanceof EquipmentDictionary dictionary)for(EquipmentDefinition definition:dictionary.entries()){
            require(definition.id()>lastEquipmentId&&definition.id()<=65535,"Equipment dictionary redefinition/order");equipment.set(definition.id());lastEquipmentId=definition.id();
        }
        else if(payload instanceof SectionPages list){int entry=0;for(SectionPage page:list.pages()){
            for(int id:page.palette())blockId(id);for(var attachment:page.attachments())attachment(attachment);
            pages.add(page.pageId(),frameCount(),entry++,0);
        }}
        else if(payload instanceof EventBatch events)for(TimedEvent event:events.events()){
            require(event.stamp().eventSeq()>0&&(lastEventSeq==null||event.stamp().eventSeq()>lastEventSeq)&&event.stamp().timeUs()>=lastTimeUs
                &&event.stamp().clientTickSeq()>=lastTickSeq,"Global event ordering");
            event(event.event(),event.stamp());lastEventSeq=event.stamp().eventSeq();lastTimeUs=event.stamp().timeUs();lastTickSeq=event.stamp().clientTickSeq();eventCount++;
        }
        else if(payload instanceof Checkpoint checkpoint){
            require(currentEpoch>0&&checkpoint.currentEpochId()==currentEpoch&&checkpoint.currentEpoch().equals(epochBody),"Checkpoint epoch/origin mismatch");
            require(checkpoint.stamp().timeUs()>=lastTimeUs&&Objects.equals(checkpoint.stamp().eventSeq(),lastEventSeq==null?0L:lastEventSeq)
                &&checkpoint.stamp().clientTickSeq()>=lastTickSeq,"Checkpoint cursor mismatch");
            require(checkpoint.sections().size()==activeSections.size()&&checkpoint.entities().size()==activeTracks.size(),"Checkpoint resident table incomplete");
            require(checkpoint.gaps().equals(observedGaps),"Checkpoint discarded or changed observed gap history");
            Set<SectionPos> sectionKeys=new HashSet<>();for(var section:checkpoint.sections()){
                section(section);require(sectionKeys.add(section.pos())&&section.ref().equals(activeSections.get(section.pos())),"Checkpoint section identity mismatch");
                require(section.captureTimeUs()<=checkpoint.stamp().timeUs()&&section.captureSeq()<=checkpoint.stamp().eventSeq(),"Future checkpoint section");
                if(unknownSections.contains(section.ref()))require(section.coverage()!=Coverage.KNOWN&&(section.fidelityMask()&Fidelity.GAP_IN_HISTORY.bit())!=0,
                    "Checkpoint upgraded section knowledge after a gap");
            }
            Set<TrackRef> trackKeys=new HashSet<>();for(EntityState entity:checkpoint.entities()){
                require(trackKeys.add(entity.track())&&activeTracks.containsKey(entity.track())&&entity.epochId()==currentEpoch,"Checkpoint entity identity mismatch");
                fields(entity.fields());for(int id:entity.equipment().values())equipmentId(id);
                require(entity.lastStamp().timeUs()<=checkpoint.stamp().timeUs()&&entity.lastStamp().eventSeq()<=checkpoint.stamp().eventSeq()
                    &&entity.teleportEventSeq()<=checkpoint.stamp().eventSeq(),"Future checkpoint entity");
                if(unknownSpatial.contains(entity.track()))require(entity.fields().position()==null&&entity.absolutePose()==null
                    &&entity.fields().fidelityMask()!=null&&(entity.fields().fidelityMask()&Fidelity.GAP_IN_HISTORY.bit())!=0,"Checkpoint upgraded unknown entity spatial state");
            }
            for(var visual:checkpoint.activeVisuals())visual(visual);for(var gap:checkpoint.gaps())gap(gap);
            checkpoints.add(offset,checkpoint.stamp().timeUs(),checkpoint.stamp().eventSeq(),currentEpoch);
            lastTimeUs=checkpoint.stamp().timeUs();lastTickSeq=checkpoint.stamp().clientTickSeq();
        }
        else if(payload instanceof FinalIndex index){
            indexPhase=true;
            for(var item:index.checkpoints()){
                require(indexCheckpointCount<checkpoints.size(),"Index references unknown checkpoint");
                require(item.equals(checkpoint(indexCheckpointCount++)),"Index checkpoint tuple/offset mismatch");
            }
            for(var item:index.epochs())require(epochs.find(item.epochId())>=0,"Index references unknown epoch");
        }
        else if(payload instanceof Footer end){
            require(indexPhase&&indexCheckpointCount==checkpoints.size(),"Missing/incomplete FINAL_INDEX");
            require(end.lastFrameSeq()==frame.sequence()&&end.totalFrames()==frameCount()+1L&&end.totalEvents()==eventCount
                &&Objects.equals(end.lastEventSeq(),lastEventSeq)&&end.totalFileBytes()==offset+encodedLength,"Footer totals mismatch");footer=true;
        }
        frames.add(offset,encodedLength,rawType,crc);lastFrameBase=frame.baseTimeUs();
    }
    private void event(Event event,Stamp stamp)throws EprjException{
        if(event instanceof EpochBegin begin){
            epochs.add(begin.epochId(),stamp.timeUs(),stamp.eventSeq(),0);currentEpoch=begin.epochId();epochBody=begin;activeSections.clear();activeTracks.clear();unknownSections.clear();unknownSpatial.clear();
        }
        else if(event instanceof SectionState state){
            section(state);require(state.epochId()==currentEpoch&&state.captureTimeUs()<=stamp.timeUs()&&state.captureSeq()<=stamp.eventSeq(),"Section context/capture mismatch");
            SectionRef previous=activeSections.get(state.pos());require(previous==null||state.incarnationId()>=previous.incarnationId(),"Stale section incarnation");
            if(previous==null)require(activeSections.size()<512,"Resident section cap");
            if(!sectionHistory.contains(state.ref())){ledger.reserve(192);sectionHistory.add(state.ref());}activeSections.put(state.pos(),state.ref());
            if(state.coverage()==Coverage.KNOWN){
                require(validBaseline(state),"Section baseline retroactively covers a gap");unknownSections.remove(state.ref());
            }
        }
        else if(event instanceof BlockChange block){activeSection(block.ref());blockId(block.beforeStateId());blockId(block.afterStateId());}
        else if(event instanceof SectionUnload unload){activeSection(unload.ref());activeSections.remove(unload.pos());unknownSections.remove(unload.ref());}
        else if(event instanceof EntitySpawn spawn){
            require(spawn.epochId()==currentEpoch&&types.get(spawn.typeId()),"Spawn type/epoch reference");require(activeTracks.size()<256,"Resident track cap");
            tracks.add(spawn.track().trackId(),spawn.track().generation(),spawn.epochId(),stamp.eventSeq());fields(spawn.fields());activeTracks.put(spawn.track(),spawn.epochId());
        }
        else if(event instanceof EntitySample sample){activeTrack(sample.track());fields(sample.fields());if(sample.fields().position()!=null)unknownSpatial.remove(sample.track());}
        else if(event instanceof EntityAppearance appearance){activeTrack(appearance.track());for(int id:appearance.equipment().values())equipmentId(id);}
        else if(event instanceof EntityAnimation animation)activeTrack(animation.track());
        else if(event instanceof EntityTeleport teleport){activeTrack(teleport.track());unknownSpatial.remove(teleport.track());}
        else if(event instanceof EntityDespawn despawn){activeTrack(despawn.track());activeTracks.remove(despawn.track());unknownSpatial.remove(despawn.track());}
        else if(event instanceof CombatEvent combat){if(combat.actor()!=null)track(combat.actor());if(combat.target()!=null)track(combat.target());
            require(combat.sourceEventSeq()==null||combat.sourceEventSeq()<=stamp.eventSeq(),"Forward combat event reference");}
        else if(event instanceof VisualEvent visual)visual(visual);
        else if(event instanceof GapEvent gap){
            gap(gap);require(gap.startUs()<=stamp.timeUs(),"Gap starts in the future");
            require(observedGaps.size()<1024,"Gap history cap");ledger.reserve(256+newGapIndexBytes(gap));observedGaps.add(gap);indexGap(gap);
            for(SectionRef section:activeSections.values())if(affects(gap,section))unknownSections.add(section);
            for(var track:activeTracks.entrySet())if(gap.scope()==GapScope.ALL||gap.scope()==GapScope.EPOCH&&Objects.equals(gap.epochId(),track.getValue())
                ||gap.scope()==GapScope.TRACK&&gap.track().equals(track.getKey()))unknownSpatial.add(track.getKey());
        }
        else if(event instanceof MatchRoundEvent match){if(match.epochId()!=null)require(epochs.find(match.epochId())>=0,"Unknown match epoch");for(var p:match.participants())if(p.track()!=null)track(p.track());}
    }
    private void section(SectionState state)throws EprjException{require(epochs.find(state.epochId())>=0&&pages.find(state.pageId())>=0,"Forward section epoch/page reference");}
    private void activeSection(SectionRef ref)throws EprjException{require(ref.epochId()==currentEpoch&&ref.equals(activeSections.get(ref.pos())),"Unknown/stale section incarnation");}
    private void track(TrackRef ref)throws EprjException{int n=tracks.find(ref.trackId());require(n>=0&&tracks.get(n,1)==ref.generation(),"Unknown track generation");}
    private void activeTrack(TrackRef ref)throws EprjException{track(ref);require(activeTracks.containsKey(ref),"Expired track reference");}
    private void fields(EntityFields fields)throws EprjException{if(fields.appearanceRef()!=null){require(fields.appearanceRef()<=65535,"Equipment reference overflow");equipmentId(fields.appearanceRef().intValue());}}
    private void visual(VisualEvent visual)throws EprjException{
        switch(visual.scope()){case TRACK->track(visual.track());case SECTION->require(sectionHistory.contains(visual.section()),"Unknown section visual reference");case EPOCH->require(epochs.find(visual.epochId())>=0,"Unknown visual epoch");}attachment(visual.attachment());
    }
    private void attachment(VisualAttachment attachment)throws EprjException{
        VisualData data=attachment.data();if(data instanceof ProjectileVisual projectile&&projectile.descriptorId()!=null)equipmentId(projectile.descriptorId());
        if(data instanceof ItemVisual item)equipmentId(item.descriptorId());if(data instanceof TntVisual tnt&&tnt.blockStateId()!=null)blockId(tnt.blockStateId());
    }
    private void gap(GapEvent gap)throws EprjException{
        switch(gap.scope()){case ALL->{}case EPOCH->require(epochs.find(gap.epochId())>=0,"Unknown gap epoch");case SECTION->require(sectionHistory.contains(gap.section()),"Unknown gap section");case TRACK->track(gap.track());}
    }
    private long newGapIndexBytes(GapEvent gap){return switch(gap.scope()){
        case ALL->allGapConstraint==null?64:0;
        case EPOCH->epochGapConstraints.containsKey(gap.epochId())?0:128;
        case SECTION->sectionGapConstraints.containsKey(gap.section())?0:192;
        case TRACK->0;
    };}
    private void indexGap(GapEvent gap){
        switch(gap.scope()){
            case ALL->{if(allGapConstraint==null)allGapConstraint=new GapConstraint(gap);else allGapConstraint.include(gap);}
            case EPOCH->{GapConstraint constraint=epochGapConstraints.get(gap.epochId());if(constraint==null)epochGapConstraints.put(gap.epochId(),new GapConstraint(gap));else constraint.include(gap);}
            case SECTION->{GapConstraint constraint=sectionGapConstraints.get(gap.section());if(constraint==null)sectionGapConstraints.put(gap.section(),new GapConstraint(gap));else constraint.include(gap);}
            case TRACK->{}
        }
    }
    private boolean validBaseline(SectionState state){
        GapConstraint epoch=epochGapConstraints.get(state.epochId()),section=sectionGapConstraints.get(state.ref());
        return (allGapConstraint==null||allGapConstraint.allows(state))&&(epoch==null||epoch.allows(state))&&(section==null||section.allows(state));
    }
    private void blockId(int id)throws EprjException{require(id==0||id>0&&id<=65535&&blocks.get(id),"Forward block dictionary reference");}
    private void equipmentId(int id)throws EprjException{require(id==0||id>0&&id<=65535&&equipment.get(id),"Forward equipment reference");}
    private static boolean affects(GapEvent gap,SectionRef section){return gap.scope()==GapScope.ALL||gap.scope()==GapScope.EPOCH&&Objects.equals(gap.epochId(),section.epochId())
        ||gap.scope()==GapScope.SECTION&&Objects.equals(gap.section(),section);}
    private static void require(boolean condition,String reason)throws EprjException{if(!condition)throw new EprjException("REFERENCES",reason);}
    @Override public void close(){if(closed)return;closed=true;frames.clear();pages.clear();epochs.clear();tracks.clear();checkpoints.clear();
        activeSections=Map.of();activeTracks=Map.of();sectionHistory=Set.of();unknownSections=Set.of();unknownSpatial=Set.of();observedGaps=List.of();
        epochGapConstraints=Map.of();sectionGapConstraints=Map.of();allGapConstraint=null;blocks=null;types=null;equipment=null;epochBody=null;ledger.close();}
}
