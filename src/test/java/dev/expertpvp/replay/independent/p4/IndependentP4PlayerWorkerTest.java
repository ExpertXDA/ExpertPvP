package dev.expertpvp.replay.independent.p4;

import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.player.*;
import dev.expertpvp.replay.storage.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;
import static org.junit.jupiter.api.Assertions.*;

/** Real EPRJ inputs and held actual worker phases. No completed-future simulation or Minecraft objects. */
final class IndependentP4PlayerWorkerTest {
    @TempDir Path temporary;
    private static final TrackRef TRACK=new TrackRef(1,1);
    private static final Stamp FIRST=new Stamp(100,2,1001), MID=new Stamp(200,3,1002), LAST=new Stamp(300,6,1004);

    private Path fixture() throws Exception {
        UUID recording=new UUID(73,91);
        Path file=temporary.resolve(recording+".eprj");
        String meta="{\"gameVersion\":\"1.21.11\",\"modVersion\":\"0.3.0-alpha.1\",\"formatFeatures\":[\"payload-schema-1\"],\"dictionaryVersion\":1,\"capturePolicy\":\"CLIENT_OBSERVED_BOUNDED\",\"privacyFlags\":{\"recordChat\":false,\"recordTokens\":false,\"recordHiddenInventories\":false,\"uploadTelemetry\":false}}";
        EntityFields initial=new EntityFields(new Position(0,0,0),new Rotation(0,0),new BodyHead(0,0),null,Pose.STANDING,0,
            new Bounds(-.3f,0,-.3f,.3f,1.8f,.3f),1f,0L,null,0L);
        try(var writer=new EprjJournalWriter(file,new Header(recording,0,774,1),EprjLimits.DEFAULT)){
            writer.append(new Frame(0,0,FrameType.META,true,new Meta(meta)));
            writer.append(new Frame(1,0,FrameType.ENTITY_TYPE_DICTIONARY,true,new TypeDictionary(List.of(new TypeDefinition(1,"minecraft:player","expertpvp:player",1,31)))));
            writer.append(new Frame(2,0,FrameType.EPOCH_BEGIN,true,new EventBatch(FrameType.EPOCH_BEGIN,List.of(new TimedEvent(new Stamp(0,1,1000),new EpochBegin(1,"minecraft:overworld",-16,64,-16,Reason.MANUAL,null))))));
            writer.append(new Frame(3,100,FrameType.ENTITY_EVENTS,true,new EventBatch(FrameType.ENTITY_EVENTS,List.of(new TimedEvent(FIRST,new EntitySpawn(TRACK,1,1,17,new UUID(5,6),initial))))));
            writer.append(new Frame(4,200,FrameType.ENTITY_EVENTS,true,new EventBatch(FrameType.ENTITY_EVENTS,List.of(
                new TimedEvent(MID,sample(4096)),new TimedEvent(new Stamp(200,4,1002),new EntityAnimation(TRACK,new Animation(AnimationChannel.SWING,200,500_000,0,Hand.OFF,null,null,null,null))),
                new TimedEvent(new Stamp(200,5,1003),sample(8192))))));
            writer.append(new Frame(5,300,FrameType.ENTITY_EVENTS,true,new EventBatch(FrameType.ENTITY_EVENTS,List.of(new TimedEvent(LAST,sample(12288))))));
            writer.commit(Reason.MANUAL);
        }
        return file;
    }
    private static EntitySample sample(int x){return new EntitySample(TRACK,new EntityFields(new Position(x,0,0),null,null,null,null,null,null,null,null,null,null));}
    private static void await(BooleanSupplier ready)throws Exception{long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);while(!ready.getAsBoolean()){if(System.nanoTime()>end)fail("Bounded worker condition timed out");Thread.sleep(2);}}
    private static ReplayFileSource.Selection selected(ReplayPlayerController player)throws Exception{
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
        while(System.nanoTime()<end){var selection=player.poll();if(selection.isPresent())return selection.orElseThrow();if(player.diagnostics().state()==ReplayPlayerController.State.ERROR)fail(player.diagnostics().error());Thread.sleep(2);}
        throw new AssertionError("Real worker failed to publish a selection");
    }
    private static int x(ReplayFileSource.Selection selection){return selection.before().entities().get(TRACK).fields().position().xQ();}
    private static void closeAndDrain(ReplayPlayerController player,ByteBudget budget)throws Exception{player.close();await(player::resourcesReleased);assertEquals(0,budget.used());}

    @Test @Timeout(15) void view04_repeatedExactTargetAndSameTimeSequenceUseOnePersistentSource()throws Exception{
        Path file=fixture();Thread caller=Thread.currentThread();AtomicInteger opens=new AtomicInteger();
        ByteBudget budget=new ByteBudget(96L*1024*1024);
        var player=new ReplayPlayerController(budget,(phase,cancelled)->{assertNotSame(caller,Thread.currentThread());if(phase==ReplayPlayerController.IoPhase.BEFORE_OPEN)opens.incrementAndGet();});
        try{
            player.open(file,FIRST);try(var first=selected(player)){assertEquals(0,x(first));assertEquals(FIRST,first.selected());}
            player.seek(MID);String hash;
            try(var middle=selected(player)){assertEquals(4096,x(middle));hash=middle.beforeHash();assertEquals(MID,middle.selected());}
            player.seek(LAST);try(var end=selected(player)){assertEquals(12288,x(end));}
            player.seek(MID);try(var repeated=selected(player)){
                assertEquals(4096,x(repeated));assertEquals(hash,repeated.beforeHash());
                assertThrows(UnsupportedOperationException.class,()->repeated.types().put(2,new TypeDefinition(2,"minecraft:pig","expertpvp:living_common",1,1)));
            }
            player.seek(new Stamp(200,5,1003));try(var sameTime=selected(player)){assertEquals(8192,x(sameTime));}
            assertEquals(1,opens.get(),"Seeking must not rescan/reopen the whole file");
            assertEquals(1,player.diagnostics().openSources());
        }finally{closeAndDrain(player,budget);}
    }

    @Test @Timeout(15) void view09_11_closeHeldActualUnpublishedCandidateCancelsGenerationAndFreesEveryLease()throws Exception{
        Path file=fixture();Thread caller=Thread.currentThread();CountDownLatch reached=new CountDownLatch(1),release=new CountDownLatch(1);AtomicBoolean observedCancel=new AtomicBoolean();
        ByteBudget budget=new ByteBudget(96L*1024*1024);
        var player=new ReplayPlayerController(budget,(phase,cancelled)->{
            assertNotSame(caller,Thread.currentThread());
            if(phase==ReplayPlayerController.IoPhase.BEFORE_PUBLICATION){reached.countDown();if(!release.await(5,TimeUnit.SECONDS))throw new AssertionError("Held publication timeout");observedCancel.set(cancelled.getAsBoolean());}
        });
        try{
            player.open(file,MID);assertTrue(reached.await(5,TimeUnit.SECONDS));
            assertTrue(player.diagnostics().workPending());assertTrue(budget.used()>0,"Actual candidate/session must be held");
            long generation=player.diagnostics().sourceGeneration();player.close();
            assertTrue(player.diagnostics().sourceGeneration()>generation);assertTrue(player.poll().isEmpty());
            assertFalse(player.resourcesReleased(),"A held worker candidate cannot already be retired");
            release.countDown();await(player::resourcesReleased);assertTrue(observedCancel.get());
            assertTrue(player.poll().isEmpty());assertEquals(0,budget.used());
        }finally{release.countDown();closeAndDrain(player,budget);}
    }

    @Test @Timeout(15) void view09_supersededPendingSeekCannotPublishAnOlderTarget()throws Exception{
        Path file=fixture();CountDownLatch reached=new CountDownLatch(1),release=new CountDownLatch(1);AtomicBoolean once=new AtomicBoolean();
        ByteBudget budget=new ByteBudget(96L*1024*1024);
        var player=new ReplayPlayerController(budget,(phase,cancelled)->{if(phase==ReplayPlayerController.IoPhase.BEFORE_PUBLICATION&&once.compareAndSet(false,true)){reached.countDown();if(!release.await(5,TimeUnit.SECONDS))throw new AssertionError("Held stale selection timeout");}});
        try{
            player.open(file,FIRST);assertTrue(reached.await(5,TimeUnit.SECONDS));long oldControl=player.diagnostics().controlGeneration();
            player.seek(LAST);assertTrue(player.diagnostics().controlGeneration()>oldControl);release.countDown();
            try(var newest=selected(player)){assertEquals(LAST,newest.selected());assertEquals(12288,x(newest));}
            assertTrue(player.poll().isEmpty());
        }finally{release.countDown();closeAndDrain(player,budget);}
    }

    @Test @Timeout(15) void view11_polledSelectionOwnsItsLeaseAfterControllerCloseUntilConsumerRetiresIt()throws Exception{
        Path file=fixture();ByteBudget budget=new ByteBudget(96L*1024*1024);var player=new ReplayPlayerController(budget);
        ReplayFileSource.Selection held=null;
        try{
            player.open(file,MID);held=selected(player);player.close();
            assertFalse(player.resourcesReleased());assertEquals(4096,x(held));assertTrue(budget.used()>0);
            held.close();held=null;await(player::resourcesReleased);assertEquals(0,budget.used());
        }finally{if(held!=null)held.close();closeAndDrain(player,budget);}
    }
}
