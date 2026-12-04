package dev.expertpvp.test;

import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.playback.SceneSnapshot;
import dev.expertpvp.replay.playback.SeekEngine;
import dev.expertpvp.replay.playback.SceneMaterializer;
import dev.expertpvp.replay.storage.EprjJournalReader;
import dev.expertpvp.replay.storage.EprjLimits;
import dev.expertpvp.replay.storage.ByteBudget;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.function.Predicate;

/** Independent actual-file inspection. Native oracle values are never taken from these decoded DTOs. */
public final class ReplayP2Journal implements AutoCloseable {
    public final EprjJournalReader reader;
    public final ByteBudget budget=new ByteBudget(EprjLimits.DEFAULT.managedBytes());
    public final Map<Integer,BlockDefinition> blocks=new LinkedHashMap<>();
    public final Map<Integer,TypeDefinition> types=new LinkedHashMap<>();
    public final Map<Integer,EquipmentDescriptor> equipment=new LinkedHashMap<>();
    public final List<TimedEvent> events=new ArrayList<>();
    public final Map<String,Long> eventCounts=new TreeMap<>();
    public Stamp lastStamp=new Stamp(0,0,0);
    public ReplayP2Journal(Path path)throws Exception{
        this(path,false);
    }
    public ReplayP2Journal(Path path,boolean boundedPrefixDiagnostic)throws Exception{
        if(boundedPrefixDiagnostic&&Files.size(path)>8L*1024*1024)throw new AssertionError("Test prefix exceeds8MiB fixture cap");
        var limits=boundedPrefixDiagnostic?new EprjLimits(8L*1024*1024,96L*1024*1024,16L*1024*1024,32L*1024*1024,8192):EprjLimits.DEFAULT;
        reader=new EprjJournalReader(path,limits,budget);
        try{for(int index=0;index<reader.frameCount();index++){
            Frame frame=reader.readFrame(index);
            if(frame.payload() instanceof BlockDictionary dictionary)for(BlockDefinition entry:dictionary.entries())blocks.put(entry.id(),entry);
            else if(frame.payload() instanceof TypeDictionary dictionary)for(TypeDefinition entry:dictionary.entries())types.put(entry.id(),entry);
            else if(frame.payload() instanceof EquipmentDictionary dictionary)for(EquipmentDefinition entry:dictionary.entries())equipment.put(entry.id(),entry.descriptor());
            else if(frame.payload() instanceof EventBatch batch)for(TimedEvent event:batch.events()){
                events.add(event);eventCounts.merge(event.event().getClass().getSimpleName(),1L,Long::sum);
                if(boundedPrefixDiagnostic&&events.size()>8192)throw new AssertionError("Test prefix exceeds8192-event fixture cap");
                if(event.stamp().compareTo(lastStamp)>0)lastStamp=event.stamp();
            }
            else if(frame.payload() instanceof Checkpoint checkpoint&&checkpoint.stamp().compareTo(lastStamp)>0)lastStamp=checkpoint.stamp();
        }}catch(Exception|Error failure){try{reader.close();}catch(Exception cleanup){failure.addSuppressed(cleanup);}throw failure;}
    }
    /** Explicit test-only diagnostic, not the standard partial-playback/recovery UI. Only accepted verified frames. */
    public void verifiedPrefixDiagnostic(SceneUse use)throws Exception{
        if(reader.status()!=EprjJournalReader.Status.RECOVERABLE||reader.telemetry().fileBytes()>8L*1024*1024||reader.frameCount()>8192||events.size()>8192)
            throw new AssertionError("Verified-prefix diagnostic admission failed");
        Map<Long,EprjJournalReader.PageLease> pinned=new LinkedHashMap<>();
        try(var sceneEnvelope=budget.reserve(16L*1024*1024)){
            SceneMaterializer materializer=new SceneMaterializer(id->{try{
                if(!pinned.containsKey(id)){if(pinned.size()>=128)throw new AssertionError("Test prefix page cap128");pinned.put(id,reader.leasePage(id));}return pinned.get(id).page();
            }catch(java.io.IOException failure){throw new UncheckedIOException(failure);}});
            for(int index=0;index<reader.frameCount();index++)try(var frame=reader.leaseFrame(index)){
                if(frame.frame().payload() instanceof EventBatch batch)for(TimedEvent event:batch.events())materializer.accept(event);
            }
            use.inspect(materializer.snapshotAt(lastStamp));
        }finally{for(var lease:pinned.values())lease.close();}
    }
    @FunctionalInterface public interface SceneUse {void inspect(SceneSnapshot snapshot)throws Exception;}
    public void at(Stamp target,SceneUse use)throws Exception{
        try(var source=reader.openSession();var engine=new SeekEngine(source,reader.seekIndex())){
            var result=engine.execute(engine.begin(target,null));
            if(!result.published()||result.scene()==null)throw new AssertionError("Actual EPRJ seek failed at "+target);
            use.inspect(result.scene());
        }
    }
    public List<TimedEvent> between(Stamp from,Stamp to,Predicate<Event> wanted){
        return events.stream().filter(event->event.stamp().compareTo(from)>0&&event.stamp().compareTo(to)<=0&&wanted.test(event.event())).toList();
    }
    public static TrackRef track(SceneSnapshot scene,UUID uuid){
        for(EntityState state:scene.entities().values())if(uuid.equals(state.spawn().participantUuid()))return state.track();
        return null;
    }
    public static TrackRef networkTrack(SceneSnapshot scene,int networkId){
        TrackRef found=null;
        for(EntityState state:scene.entities().values())if(Objects.equals(state.spawn().networkId(),networkId)){
            if(found!=null)throw new AssertionError("Two active recorded lifetimes share native network id "+networkId);
            found=state.track();
        }
        return found;
    }
    public String state(SceneSnapshot scene,int x,int y,int z){
        var root=scene.sections().get(new SectionPos(Math.floorDiv(x,16),Math.floorDiv(y,16),Math.floorDiv(z,16)));
        if(root==null)return "<ABSENT>";
        int index=Math.floorMod(x,16)+16*Math.floorMod(z,16)+256*Math.floorMod(y,16);
        if(!root.cells().knownAt(index))return "<UNKNOWN>";
        return canonical(root.cells().stateAt(index));
    }
    public String canonical(int id){
        if(id==0)return "<UNKNOWN>";
        BlockDefinition state=Objects.requireNonNull(blocks.get(id),"Missing recorded block definition "+id);
        StringBuilder text=new StringBuilder(state.key());
        if(!state.properties().isEmpty()){
            text.append('[');boolean first=true;
            for(var property:new TreeMap<>(state.properties()).entrySet()){
                if(!first)text.append(',');first=false;text.append(property.getKey()).append('=').append(property.getValue());
            }
            text.append(']');
        }
        return text.toString();
    }
    public String item(EntityState state,EquipmentSlot slot){
        int id=state.equipment().getOrDefault(slot,0);if(id==0)return "minecraft:air";
        return Objects.requireNonNull(equipment.get(id),"Missing recorded descriptor "+id).itemKey();
    }
    @Override public void close()throws Exception{reader.close();if(budget.used()!=0)throw new AssertionError("Test journal retained managed envelope/leases: "+budget.used());}
}
