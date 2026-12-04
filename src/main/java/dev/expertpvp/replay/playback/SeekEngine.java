package dev.expertpvp.replay.playback;

import dev.expertpvp.replay.model.EprjModel.*;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Objects;

/** Worker-side streaming seek. Construction starts no worker and performs no I/O. */
public final class SeekEngine implements AutoCloseable {
    public interface EventCursor extends AutoCloseable {
        boolean hasNext() throws IOException;
        TimedEvent next() throws IOException;
        @Override void close() throws IOException;
    }
    public interface Source {
        SceneMaterializer.PageResolver pages();
        Checkpoint readCheckpoint(CheckpointIndex index) throws IOException;
        /** null checkpoint means start at the validated journal beginning; exclude its own state events. */
        EventCursor eventsAfter(CheckpointIndex checkpoint) throws IOException;
    }
    public record Request(long generation,Stamp target,Long epochId){}
    public record Result(boolean published,boolean cancelled,long replayedEvents,SceneSnapshot scene){}
    private final Source source;
    private final CheckpointSeekIndex index;
    private final SceneMaterializer.Limits limits;
    private final GenerationPublication<SceneSnapshot> publication=new GenerationPublication<>();
    private final long maxReplayedEvents;
    public SeekEngine(Source source,CheckpointSeekIndex index){this(source,index,SceneMaterializer.Limits.DEFAULT,1_000_000);}
    public SeekEngine(Source source,CheckpointSeekIndex index,SceneMaterializer.Limits limits,long maxReplayedEvents){
        this.source=Objects.requireNonNull(source);this.index=Objects.requireNonNull(index);this.limits=Objects.requireNonNull(limits);
        if(maxReplayedEvents<1||maxReplayedEvents>10_000_000)throw new IllegalArgumentException("Invalid seek work cap");this.maxReplayedEvents=maxReplayedEvents;
    }
    public Request begin(Stamp target,Long epochId){return new Request(publication.begin(),Objects.requireNonNull(target),epochId);}
    public GenerationPublication<SceneSnapshot> publication(){return publication;}
    /** Call on a reader worker. No game objects are read, mutated or published by this engine. */
    public Result execute(Request request) throws IOException {
        try{return executeInternal(request);}
        catch(UncheckedIOException ex){throw ex.getCause();}
        catch(IllegalArgumentException|IllegalStateException ex){throw new IOException("Invalid or over-budget replay scene",ex);}
    }
    private Result executeInternal(Request request) throws IOException {
        if(stale(request))return new Result(false,true,0,null);
        CheckpointIndex checkpointIndex=index.floor(request.target(),request.epochId()).orElse(null);
        SceneMaterializer candidate=new SceneMaterializer(source.pages(),limits);Stamp restored=null;
        if(checkpointIndex!=null){
            Checkpoint checkpoint=source.readCheckpoint(checkpointIndex);
            if(checkpoint.stamp().timeUs()!=checkpointIndex.timeUs()||checkpoint.stamp().eventSeq()!=checkpointIndex.eventSeq()
                ||checkpoint.currentEpochId()!=checkpointIndex.epochId())throw new IOException("Derived index disagrees with checkpoint");
            candidate.restore(checkpoint);restored=checkpoint.stamp();
        }
        if(stale(request))return new Result(false,true,0,null);
        long events=0,scanned=0;
        try(EventCursor cursor=source.eventsAfter(checkpointIndex)){
            while(cursor.hasNext()){
                if(stale(request))return new Result(false,true,events,null);
                TimedEvent event=cursor.next();
                if(++scanned>maxReplayedEvents)throw new IOException("Seek event work cap exceeded");
                if(restored!=null&&event.stamp().compareTo(restored)<=0)continue;
                if(event.stamp().compareTo(request.target())>0)break;
                candidate.accept(event);events++;
            }
        }
        if(stale(request))return new Result(false,true,events,null);
        SceneSnapshot scene=candidate.snapshotAt(request.target());
        if(request.epochId()!=null&&(scene.epoch()==null||scene.epoch().epochId()!=request.epochId()))throw new IOException("Target is outside the requested epoch");
        boolean published=publication.publish(request.generation(),scene);
        return new Result(published,!published,events,published?scene:null);
    }
    private boolean stale(Request request){return publication.closed()||publication.generation()!=request.generation();}
    @Override public void close(){publication.close();}
}
