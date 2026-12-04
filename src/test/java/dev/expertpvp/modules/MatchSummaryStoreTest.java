package dev.expertpvp.modules;

import dev.expertpvp.analytics.*;
import dev.expertpvp.timeline.TimelineStamp;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.*;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import static dev.expertpvp.analytics.AnalyticsModel.*;
import static org.junit.jupiter.api.Assertions.*;

class MatchSummaryStoreTest {
    @TempDir Path temporary;
    private static final UUID ID=new UUID(0,1),SELF=new UUID(0,2),OTHER=new UUID(0,3);
    private static final String LITERAL="""
        {"schema":1,"summary":["00000000-0000-0000-0000-000000000001","00000000-0000-0000-0000-000000000002",[0,1,0],[100,2,0],"UNKNOWN","","literal.metrics/1",true,{},[],[],["00000000-0000-0000-0000-000000000001","00000000-0000-0000-0000-000000000002",[0,1,0],[["expertpvp.metrics/1",0.9,3000000,2000000,50,150,2],64,true,[]],[],[100,2,0],"UNKNOWN","",null]]}
        """;
    private static MatchSummary fixture(){
        var collector=new AnalyticsCollector(ID,SELF,new TimelineStamp(0,1,0),AnalyticsConfig.defaults());collector.resume(new TimelineStamp(0,1,0),1L,0L);
        long seq=1,time=0;List<Observation> observations=List.of(
            new Boundary(BoundaryKind.ROUND_START,Outcome.UNKNOWN,"OBSERVED"),new PhysicalClick(Button.LEFT,true),
            new AttackAttempt(OTHER,.9,5.0,DistanceFormula.CENTER_3D,true),new Swing(Hand.OFF),
            new HitEvidence(4L,SELF,OTHER,HitOutcome.CONFIRMED,null,true),new SelfHealth(7,20,2),
            new DamageObserved(null,SELF,null),new CriticalObserved(null,OTHER,false),new PingSample(120),new ParticipantPing(OTHER,"Opponent",82),
            new SelfLife(true,false),new SpatialBoundary(OTHER),new CoverageGap("native observation gap"),
            new Boundary(BoundaryKind.ROUND_END,Outcome.WIN,"OBSERVED"));
        for(Observation data:observations){time+=1000;collector.accept(new ObservedEvent(new TimelineStamp(time,++seq,seq),1L,data,Quality.CONFIRMED,Provenance.SERVER_PROFILE,"fixture.literal"));}
        return collector.finish(new TimelineStamp(20_000,++seq,seq),Outcome.WIN,"OBSERVED");
    }
    @Test void constructionAndCloseHaveNoWorkerDirectoryOrImplicitWrite(){
        Path root=temporary.resolve("absent").resolve("stats");var store=new MatchSummaryStore(root);
        assertFalse(Files.exists(root));assertFalse(store.diagnostics().workerStarted());assertEquals(0,store.diagnostics().workerThreads());store.close();assertFalse(Files.exists(root));assertFalse(store.diagnostics().workerStarted());
        assertThrows(ExecutionException.class,()->store.load(ID).get(5,TimeUnit.SECONDS));assertFalse(Files.exists(root));
    }
    @Test void explicitOperationDoesNotLeaveAPermanentIdleWorker()throws Exception{
        try(var store=new MatchSummaryStore(temporary.resolve("idle"))){store.persist(fixture()).get(10,TimeUnit.SECONDS);
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);while(store.diagnostics().workerThreads()!=0&&System.nanoTime()<deadline)Thread.sleep(10);
            assertEquals(0,store.diagnostics().workerThreads());assertTrue(store.diagnostics().workerStarted());assertEquals(0,store.diagnostics().pendingJobs());
            assertEquals(ID,store.load(ID).get(10,TimeUnit.SECONDS).matchId());
        }
    }
    @Test void sealedArchiveMovesToStoreWorkerWithoutRunningReductionOnOwner()throws Exception{
        var collector=new AnalyticsCollector(ID,SELF,new TimelineStamp(0,1,0),AnalyticsConfig.defaults());collector.resume(new TimelineStamp(0,1,0),1L,0L);
        collector.accept(new ObservedEvent(new TimelineStamp(100,2,1),1L,new SelfHealth(7,20,0),Quality.OBSERVED,Provenance.CLIENT_OBSERVED,"fixture.own_health"));
        Archive archive=collector.seal(new TimelineStamp(200,3,2),Outcome.UNKNOWN,"MANUAL");assertTrue(collector.diagnostics().closed());assertEquals(2,archive.events().size());
        try(var store=new MatchSummaryStore(temporary.resolve("worker"))){var completed=store.persistArchive(archive).get(10,TimeUnit.SECONDS);
            assertEquals(7,completed.summary().metrics().get("self_hp_min").value());assertEquals(1,completed.stored().rounds());assertEquals(ID+".combat.json",completed.stored().fileName());assertTrue(store.diagnostics().workerStarted());assertEquals(1,store.diagnostics().completed());}
    }
    @Test void completeClosedObservationRoundtripPreservesExpectedFieldsAndRegeneration()throws Exception{
        MatchSummary original=fixture();Path root=temporary.resolve("stats");
        try(var store=new MatchSummaryStore(root)){
            var saved=store.persist(original).get(10,TimeUnit.SECONDS);assertEquals(ID,saved.matchId());assertEquals(original.moments().size(),saved.moments());
            MatchSummary loaded=store.load(ID).get(10,TimeUnit.SECONDS);assertEquals(original,loaded);
            assertEquals(7,loaded.metrics().get("self_hp_min").value());assertNull(loaded.metrics().get("received_damage_amount").value());
            assertEquals(14,loaded.archive().events().stream().map(e->e.data().getClass()).distinct().count());
            assertEquals(2,loaded.latency().size());
            var regenerated=AnalyticsCollector.regenerate(loaded.archive(),loaded.archive().config().definitions());assertEquals(original.metrics(),regenerated.metrics());
            assertTrue(saved.bytes()>0&&saved.bytes()<=MatchSummaryStore.MAX_FILE_BYTES);
            try(var files=Files.list(root)){assertEquals(List.of(ID+".combat.json"),files.map(p->p.getFileName().toString()).toList());}
        }
    }
    @Test void literalSchemaIsDecodedWithoutJavaWriterAndFutureUnknownKindsFail()throws Exception{
        MatchSummary summary=MatchSummaryCodec.read(new StringReader(LITERAL));assertEquals(ID,summary.matchId());assertEquals(100,summary.end().timeUs());assertEquals("literal.metrics/1",summary.metricVersion());assertEquals(64,summary.archive().config().maxEvents());
        assertThrows(IOException.class,()->MatchSummaryCodec.read(new StringReader(LITERAL.replace("\"schema\":1","\"schema\":2"))));
        StringWriter encoded=new StringWriter();MatchSummaryCodec.write(fixture(),encoded);
        assertThrows(IOException.class,()->MatchSummaryCodec.read(new StringReader(encoded.toString().replace("\"PHYSICAL_CLICK\"","\"java.lang.Runtime\""))));
        assertThrows(IOException.class,()->MatchSummaryCodec.read(new StringReader(encoded.toString().replace("\"SWING\",\"OFF\"","\"SWING\",\"FUTURE_HAND\""))));
    }
    @Test void duplicateAndFutureOrCorruptFilesAreNeverReplacedOrRepaired()throws Exception{
        Path root=temporary.resolve("preserved");Files.createDirectories(root);Path file=root.resolve(ID+".combat.json");
        byte[] future=LITERAL.replace("\"schema\":1","\"schema\":2").getBytes(StandardCharsets.UTF_8);Files.write(file,future);
        try(var store=new MatchSummaryStore(root)){
            assertThrows(ExecutionException.class,()->store.load(ID).get(10,TimeUnit.SECONDS));assertArrayEquals(future,Files.readAllBytes(file));
            assertThrows(ExecutionException.class,()->store.persist(fixture()).get(10,TimeUnit.SECONDS));assertArrayEquals(future,Files.readAllBytes(file));
            Files.writeString(file,"{broken",StandardCharsets.UTF_8);byte[] corrupt=Files.readAllBytes(file);
            assertThrows(ExecutionException.class,()->store.load(ID).get(10,TimeUnit.SECONDS));assertArrayEquals(corrupt,Files.readAllBytes(file));
        }
    }
    @Test void strictFiniteCountsStringsDepthAndTrailingTokensRejectBeforeUnboundedData()throws Exception{
        for(String malformed:List.of(LITERAL+"{}",LITERAL.replace("\"schema\":1","\"schema\":1,\"schema\":1"),
            LITERAL.replace("0.9,3000000","1e999,3000000"),LITERAL.replace("0.9,3000000","\"NaN\",3000000"),
            LITERAL.replace("64,true,[]","262145,true,[]"),LITERAL.replace("\"literal.metrics/1\"","\""+"x".repeat(129)+"\""),
            "[".repeat(40)+"]".repeat(40))){assertThrows(IOException.class,()->MatchSummaryCodec.read(new StringReader(malformed)));}
        assertThrows(IOException.class,()->MatchSummaryCodec.read(new StringReader(LITERAL.replace("literal.metrics/1","x".repeat(25000)))));
    }
    @Test void wrongIdentityOversizedAndInvalidUtf8InputsArePreserved()throws Exception{
        Path root=temporary.resolve("bounds");Files.createDirectories(root);Path file=root.resolve(ID+".combat.json");
        try(var store=new MatchSummaryStore(root)){
            Files.writeString(file,LITERAL.replace(ID.toString(),OTHER.toString()));assertThrows(ExecutionException.class,()->store.load(ID).get(10,TimeUnit.SECONDS));
            try(FileChannel channel=FileChannel.open(file,StandardOpenOption.WRITE,StandardOpenOption.TRUNCATE_EXISTING)){channel.position(MatchSummaryStore.MAX_FILE_BYTES);channel.write(java.nio.ByteBuffer.wrap(new byte[]{0}));}
            assertThrows(ExecutionException.class,()->store.load(ID).get(10,TimeUnit.SECONDS));assertEquals(MatchSummaryStore.MAX_FILE_BYTES+1,Files.size(file));
            byte[] malformed={(byte)0xc0,(byte)0x80};Files.write(file,malformed);assertThrows(ExecutionException.class,()->store.load(ID).get(10,TimeUnit.SECONDS));assertArrayEquals(malformed,Files.readAllBytes(file));
        }
    }
    @Test void nonDirectoryAndLinkedInputAreNotFollowed()throws Exception{
        Path ordinary=temporary.resolve("ordinary");Files.writeString(ordinary,"preserve");
        try(var store=new MatchSummaryStore(ordinary.resolve("stats"))){assertThrows(ExecutionException.class,()->store.persist(fixture()).get(10,TimeUnit.SECONDS));assertEquals("preserve",Files.readString(ordinary));}
        Path root=temporary.resolve("links");Files.createDirectories(root);Path outside=temporary.resolve("outside.json");Files.writeString(outside,LITERAL);Path link=root.resolve(ID+".combat.json");
        try{Files.createSymbolicLink(link,outside);}catch(UnsupportedOperationException|FileSystemException denied){return;}
        try(var store=new MatchSummaryStore(root)){assertThrows(ExecutionException.class,()->store.load(ID).get(10,TimeUnit.SECONDS));assertEquals(LITERAL,Files.readString(outside));}
    }
}
