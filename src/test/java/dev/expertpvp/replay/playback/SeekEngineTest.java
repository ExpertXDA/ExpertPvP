package dev.expertpvp.replay.playback;

import dev.expertpvp.replay.model.EprjModel.*;
import org.junit.jupiter.api.Test;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import static dev.expertpvp.replay.playback.SceneMaterializerTest.*;
import static org.junit.jupiter.api.Assertions.*;

class SeekEngineTest {
    private static FinalIndex index(List<CheckpointIndex> checkpoints){return new FinalIndex(checkpoints,List.of(),List.of());}
    private static SeekEngine.EventCursor cursor(List<TimedEvent> events){
        var iterator=events.iterator();return new SeekEngine.EventCursor(){
            public boolean hasNext(){return iterator.hasNext();}public TimedEvent next(){return iterator.next();}public void close(){}
        };
    }
    @Test void seeksAcrossCheckpointAndFromBeginningHaveTheSameCanonicalState() throws Exception {
        Map<Long,SectionPage> pages=new HashMap<>();pages.put(1L,page(1,2));
        List<TimedEvent> history=List.of(event(0,1,epoch(1)),event(0,2,assignment(1,1,0,2,Coverage.KNOWN)),
            event(100,3,new BlockChange(1,NEGATIVE,1,17,2,1,Provenance.CLIENT_OBSERVED,null)),
            event(100,4,new BlockChange(1,NEGATIVE,1,17,1,3,Provenance.SERVER_CONFIRMED,null)),
            event(200,5,new EntitySpawn(PLAYER,1,1,42,null,fields(0,65500,Pose.STANDING))),
            event(300,6,new EntitySample(PLAYER,fields(4096,100,Pose.CROUCHING))));
        var materializer=new SceneMaterializer(pages::get);for(int i=0;i<4;i++)materializer.accept(history.get(i));
        var exported=materializer.exportCheckpoint(section->SceneMaterializer.packPage(section,2));pages.put(2L,exported.materializedPages().getFirst());
        Checkpoint checkpoint=exported.checkpoint();var offset=new CheckpointIndex(100,4,128,1);
        SeekEngine.Source source=new SeekEngine.Source(){
            public SceneMaterializer.PageResolver pages(){return pages::get;}
            public Checkpoint readCheckpoint(CheckpointIndex ignored){return checkpoint;}
            public SeekEngine.EventCursor eventsAfter(CheckpointIndex ignored){return cursor(history);}
        };
        try(var seek=new SeekEngine(source,new CheckpointSeekIndex(index(List.of(offset)),4096))){
            String targetHash=seek.execute(seek.begin(stamp(300,6),1L)).scene().canonicalHash();
            assertEquals(2,seek.execute(seek.begin(stamp(0,2),1L)).scene().sections().get(NEGATIVE).cells().stateAt(17));
            assertEquals(targetHash,seek.execute(seek.begin(stamp(300,6),1L)).scene().canonicalHash());
            var forward=new SceneMaterializer(pages::get);for(var event:history)forward.accept(event);
            assertEquals(targetHash,forward.snapshot().canonicalHash());
            assertEquals(1,seek.execute(seek.begin(stamp(100,3),1L)).scene().sections().get(NEGATIVE).cells().stateAt(17));
        }
    }
    @Test void compactIndexUsesTimeThenSequenceAndCanRetainSameEventAtLaterCheckpoint(){
        var a=new CheckpointIndex(100,3,64,1);var b=new CheckpointIndex(100,4,128,1);var c=new CheckpointIndex(200,4,256,2);
        var index=new CheckpointSeekIndex(index(List.of(a,b,c)),1024);
        assertTrue(index.floor(stamp(99,999)).isEmpty());assertEquals(a,index.floor(stamp(100,3)).orElseThrow());
        assertEquals(b,index.floor(stamp(100,4)).orElseThrow());assertEquals(b,index.floor(stamp(300,10),1L).orElseThrow());
        assertEquals(96,index.managedBytes());
        assertThrows(IllegalArgumentException.class,()->new CheckpointSeekIndex(index(List.of(b,a)),1024));
        assertThrows(IllegalArgumentException.class,()->new CheckpointSeekIndex(index(List.of(new CheckpointIndex(1,1,2048,1))),1024));
    }
    @Test void lateWorkerCannotReplaceNewerSeekAndCloseCancelsPublication() throws Exception {
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
        AtomicReference<Throwable> failure=new AtomicReference<>();
        SeekEngine.Source blocking=new SeekEngine.Source(){
            public SceneMaterializer.PageResolver pages(){return id->null;}
            public Checkpoint readCheckpoint(CheckpointIndex ignored){throw new AssertionError();}
            public SeekEngine.EventCursor eventsAfter(CheckpointIndex ignored){
                return new SeekEngine.EventCursor(){
                    boolean read;
                    public boolean hasNext() throws IOException {
                        if(!read&&Thread.currentThread().getName().equals("older-seek")){
                            entered.countDown();try{if(!release.await(3,TimeUnit.SECONDS))throw new IOException("Test latch timeout");}
                            catch(InterruptedException ex){Thread.currentThread().interrupt();throw new IOException(ex);}
                        }
                        return !read;
                    }
                    public TimedEvent next(){read=true;return event(0,1,epoch(1));}public void close(){}
                };
            }
        };
        var engine=new SeekEngine(blocking,new CheckpointSeekIndex(index(List.of()),64));var old=engine.begin(stamp(1,1),1L);
        Thread worker=new Thread(()->{try{assertTrue(engine.execute(old).cancelled());}catch(Throwable ex){failure.set(ex);}},"older-seek");worker.start();
        assertTrue(entered.await(3,TimeUnit.SECONDS));var fresh=engine.begin(stamp(2,1),1L);
        assertTrue(engine.execute(fresh).published());release.countDown();worker.join(3000);assertFalse(worker.isAlive());assertNull(failure.get());
        assertEquals(fresh.generation(),engine.publication().current().orElseThrow().generation());
        var closing=engine.begin(stamp(3,1),1L);engine.close();assertTrue(engine.execute(closing).cancelled());assertTrue(engine.publication().current().isEmpty());
    }
    @Test void workCapAndMismatchedIndexCannotPublish() throws Exception {
        List<TimedEvent> history=List.of(event(0,1,epoch(1)),event(1,2,new UserMarker(false,1,1,null,null,"example")));
        var source=new SeekEngine.Source(){
            public SceneMaterializer.PageResolver pages(){return id->null;}
            public Checkpoint readCheckpoint(CheckpointIndex ignored){return new Checkpoint(stamp(100,4),epoch(1),1L,List.of(),List.of(),List.of(),List.of(),List.of());}
            public SeekEngine.EventCursor eventsAfter(CheckpointIndex ignored){return cursor(history);}
        };
        try(var engine=new SeekEngine(source,new CheckpointSeekIndex(index(List.of()),1024),SceneMaterializer.Limits.DEFAULT,1)){
            assertThrows(IOException.class,()->engine.execute(engine.begin(stamp(10,3),1L)));assertTrue(engine.publication().current().isEmpty());
        }
        var bad=new CheckpointIndex(100,3,128,1);
        try(var engine=new SeekEngine(source,new CheckpointSeekIndex(index(List.of(bad)),1024))){
            assertThrows(IOException.class,()->engine.execute(engine.begin(stamp(200,5),1L)));assertTrue(engine.publication().current().isEmpty());
        }
    }
}
