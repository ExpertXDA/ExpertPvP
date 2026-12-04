package dev.expertpvp.replay.capture;

import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.storage.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.jupiter.api.Assertions.*;

/** Literal fake-clock scheduling assertions, independent of worker throughput or machine speed. */
final class ColdStartSchedulingTest {
    @TempDir Path directory;
    private static final SectionPos CENTRE=new SectionPos(0,4,0),NEXT=new SectionPos(-1,4,0),THIRD=new SectionPos(0,4,-1);
    private StartRequest request(String name){return new StartRequest(directory.resolve(name+".eprj"),new Header(UUID.randomUUID(),0,774,1),new Meta("{\"gameVersion\":\"1.21.11\",\"modVersion\":\"0.3.0-alpha.1\",\"formatFeatures\":[\"payload-schema-1\"],\"dictionaryVersion\":1,\"capturePolicy\":\"CLIENT_OBSERVED_BOUNDED\",\"privacyFlags\":{\"recordChat\":false,\"recordTokens\":false,\"recordHiddenInventories\":false,\"uploadTelemetry\":false}}"),new EpochSpec("minecraft:overworld",0,64,0,Reason.MANUAL,1L));}
    private static final class Source implements SectionSource {
        final AtomicLong clock;final int state;final int[] cells=new int[4096];int reads,aux;boolean current=true,exhaustEveryBatch,exhaustFinal;
        Source(AtomicLong clock,int state){this.clock=clock;this.state=state;Arrays.fill(cells,state);}
        public int readCell(SectionRef ref,int index){assertTrue(current,"Old incarnation was read after invalidation");reads++;if(exhaustEveryBatch&&(index&63)==63||exhaustFinal&&index==4095)clock.addAndGet(750_000);return cells[index];}
        public boolean current(SectionRef ref){return current;}
        public CaptureAux snapshotAux(SectionRef ref){assertTrue(current);aux++;return CaptureAux.UNKNOWN;}
    }
    @Test void exhaustedObserverSliceCannotSkipTheUnvisitedCentre()throws Exception{
        AtomicLong clock=new AtomicLong();try(var capture=new CaptureCoordinator(CaptureSettings.DEFAULT.withCellsPerTick(64),clock::get)){
            capture.start(request("unvisited")).get(5,TimeUnit.SECONDS);int state=capture.blockState("minecraft:stone",Map.of());var a=new Source(clock,state);var b=new Source(clock,state);var c=new Source(clock,state);
            capture.beginTick(0);SectionRef first=capture.acquireSection(CENTRE,a);capture.acquireSection(NEXT,b);capture.acquireSection(THIRD,c);capture.runCaptureWork(()->clock.addAndGet(750_000));capture.endTick();
            assertEquals(0,a.reads+b.reads+c.reads);assertEquals(Integer.valueOf(0),capture.telemetry().builderCursors().get(first));
            capture.beginTick(1);capture.endTick();assertEquals(64,a.reads);assertEquals(0,b.reads+c.reads,"Unavailable work must not rotate past the centre");
            assertEquals(CaptureStatus.READY,capture.finish(Reason.MANUAL).get(5,TimeUnit.SECONDS).status());
        }
    }
    @Test void partialBuilderKeepsPriorityAndEveryFiniteBuilderEventuallyFreezes()throws Exception{
        AtomicLong clock=new AtomicLong();ByteBudget budget=new ByteBudget(EprjLimits.DEFAULT.managedBytes());try(var capture=new CaptureCoordinator(CaptureSettings.DEFAULT.withCellsPerTick(64),clock::get,FrameSink.JOURNAL,budget)){
            capture.start(request("finite_fairness")).get(5,TimeUnit.SECONDS);int state=capture.blockState("minecraft:stone",Map.of());var a=new Source(clock,state);var b=new Source(clock,state);var c=new Source(clock,state);a.exhaustEveryBatch=b.exhaustEveryBatch=c.exhaustEveryBatch=true;
            capture.beginTick(0);capture.acquireSection(CENTRE,a);capture.acquireSection(NEXT,b);capture.acquireSection(THIRD,c);capture.endTick();
            for(int tick=1;tick<64;tick++){assertEquals(0,b.reads+c.reads);capture.beginTick(tick);capture.endTick();assertTrue(capture.telemetry().copiedCellsLastTick()<=64);assertEquals(750_000,capture.telemetry().lastTickNanos());}
            assertEquals(4096,a.reads);assertEquals(0,a.aux,"Deadline must defer aux/freeze");assertEquals(0,b.reads+c.reads);
            for(int tick=64;tick<=194&&capture.telemetry().builders()>0;tick++){capture.beginTick(tick);capture.endTick();assertTrue(capture.telemetry().copiedCellsLastTick()<=64);assertTrue(capture.telemetry().pendingQueueBytes()<=8L*1024*1024);assertTrue(budget.used()<=96L*1024*1024);}
            assertEquals(4096,b.reads);assertEquals(4096,c.reads);assertEquals(3,a.aux+b.aux+c.aux);assertEquals(0,capture.telemetry().builders());assertEquals(3,capture.telemetry().frozenSections());assertEquals(64,capture.telemetry().maxCellsCopiedTick());
            assertEquals(CaptureStatus.READY,capture.finish(Reason.MANUAL).get(5,TimeUnit.SECONDS).status());assertEquals(0,budget.used());
        }
    }
    @Test void completedButUnfrozenCentrePrecedesNextBuilderWithoutRereading()throws Exception{
        AtomicLong clock=new AtomicLong();try(var capture=new CaptureCoordinator(CaptureSettings.DEFAULT,clock::get)){
            capture.start(request("ready_priority")).get(5,TimeUnit.SECONDS);int state=capture.blockState("minecraft:stone",Map.of());var a=new Source(clock,state);var b=new Source(clock,state);a.exhaustFinal=b.exhaustFinal=true;
            capture.beginTick(0);SectionRef first=capture.acquireSection(CENTRE,a);capture.acquireSection(NEXT,b);capture.endTick();assertEquals(4096,a.reads);assertEquals(Integer.valueOf(4096),capture.telemetry().builderCursors().get(first));assertEquals(0,a.aux+b.reads);
            capture.beginTick(1);capture.endTick();assertEquals(4096,a.reads);assertEquals(1,a.aux);assertEquals(4096,b.reads);assertEquals(0,b.aux);
            int reads=a.reads+b.reads,aux=a.aux+b.aux;capture.finish(Reason.MANUAL).get(5,TimeUnit.SECONDS);assertEquals(reads,a.reads+b.reads,"Finish cannot perform new native cell reads");assertEquals(aux,a.aux+b.aux,"Finish cannot perform new aux reads");
        }
    }
    @Test void replacingAPinnedIncarnationContinuesAtItsSuccessor()throws Exception{
        AtomicLong clock=new AtomicLong();try(var capture=new CaptureCoordinator(CaptureSettings.DEFAULT.withCellsPerTick(64),clock::get)){
            capture.start(request("replacement")).get(5,TimeUnit.SECONDS);int state=capture.blockState("minecraft:stone",Map.of());var old=new Source(clock,state);var other=new Source(clock,state);var replacement=new Source(clock,state);
            capture.beginTick(0);SectionRef first=capture.acquireSection(CENTRE,old);capture.acquireSection(NEXT,other);capture.endTick();assertEquals(64,old.reads);old.current=false;SectionRef next=capture.replaceSection(CENTRE,replacement);assertNotEquals(first.incarnationId(),next.incarnationId());
            capture.beginTick(1);capture.endTick();assertEquals(64,old.reads);assertEquals(64,other.reads,"A newly appended incarnation must not overtake the successor");assertEquals(0,replacement.reads);
            for(int tick=2;tick<130&&capture.telemetry().builders()>0;tick++){capture.beginTick(tick);capture.endTick();}
            assertEquals(4096,other.reads);assertEquals(4096,replacement.reads);assertEquals(0,capture.telemetry().builders());assertEquals(CaptureStatus.READY,capture.finish(Reason.MANUAL).get(5,TimeUnit.SECONDS).status());
        }
    }
    @Test void continuedCopiedCellsStillNormalizeObservedCommitsAndFinishLeavesUnknownUnknown()throws Exception{
        AtomicLong clock=new AtomicLong();Path journal=request("normalization").targetEprj();try(var capture=new CaptureCoordinator(CaptureSettings.DEFAULT.withCellsPerTick(64),clock::get)){
            var request=new StartRequest(journal,new Header(UUID.randomUUID(),0,774,1),request("unused").meta(),new EpochSpec("minecraft:overworld",0,64,0,Reason.MANUAL,1L));capture.start(request).get(5,TimeUnit.SECONDS);int stone=capture.blockState("minecraft:stone",Map.of()),glass=capture.blockState("minecraft:glass",Map.of());var a=new Source(clock,stone);var b=new Source(clock,stone);
            capture.beginTick(0);SectionRef ref=capture.acquireSection(CENTRE,a);capture.acquireSection(NEXT,b);capture.endTick();a.cells[17]=glass;assertTrue(capture.blockCommit(ref,17,stone,glass,Provenance.CLIENT_OBSERVED));capture.beginTick(1);capture.endTick();assertEquals(128,a.reads);assertEquals(0,b.reads);capture.finish(Reason.MANUAL).get(5,TimeUnit.SECONDS);
            try(var reader=new EprjJournalReader(journal,EprjLimits.DEFAULT);var session=reader.openSession()){
                var scene=new dev.expertpvp.replay.playback.SceneMaterializer(session.pages());try(var events=session.eventsAfter(null)){while(events.hasNext())scene.accept(events.next());}var snapshot=scene.snapshot();var cells=snapshot.sections().get(CENTRE).cells();assertTrue(cells.knownAt(17));assertEquals(glass,cells.stateAt(17));assertTrue(cells.knownAt(127));assertFalse(cells.knownAt(128));assertEquals(0,a.aux+b.aux);
            }
        }
    }
}
