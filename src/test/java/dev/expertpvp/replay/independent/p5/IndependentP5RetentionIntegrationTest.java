package dev.expertpvp.replay.independent.p5;

import dev.expertpvp.modules.*;
import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.storage.*;
import dev.expertpvp.replay.storage.fs.*;
import dev.expertpvp.replay.storage.library.*;
import java.io.IOException;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.*;
import static org.junit.jupiter.api.Assertions.*;
import static dev.expertpvp.replay.storage.library.StorageModel.*;

/** Written-policy expectations over real Windows service/files. Author knows FS/service review; not source-unaware. */
@Timeout(45)
class IndependentP5RetentionIntegrationTest {
    @TempDir(cleanup=CleanupMode.NEVER) Path directory;
    private static final long DAY=86_400_000L,MIB=1024*1024;
    private static final String META="{\"gameVersion\":\"1.21.11\",\"modVersion\":\"0.3.0-alpha.1\",\"formatFeatures\":[\"payload-schema-1\"],\"dictionaryVersion\":1,\"capturePolicy\":\"CLIENT_OBSERVED_BOUNDED\",\"privacyFlags\":{\"recordChat\":false,\"recordTokens\":false,\"recordHiddenInventories\":false,\"uploadTelemetry\":false}}";
    private static final ReplayRetention.Policy DEFAULT=new ReplayRetention.Policy(ModuleSettings.Retention.DELETE_AFTER_REVIEW,7,20,2L*1024*1024*1024);
    private static ReplayRetention.Policy keep(int count,long bytes){return new ReplayRetention.Policy(ModuleSettings.Retention.KEEP_TEMP,7,count,bytes);}
    private static final class TestClock extends Clock {
        final AtomicLong time=new AtomicLong();public ZoneId getZone(){return ZoneOffset.UTC;}public Clock withZone(ZoneId zone){if(!zone.equals(ZoneOffset.UTC))throw new IllegalArgumentException("UTC fixture only");return this;}public Instant instant(){return Instant.ofEpochMilli(time.get());}public long millis(){return time.get();}void at(long value){time.set(value);}
    }
    private record Match(UUID recording,UUID source,Path journal,MatchManifest grouping){}
    private static <T>T get(CompletableFuture<T> future)throws Exception{return future.get(15,TimeUnit.SECONDS);}
    private static void waitFor(BooleanSupplier ready)throws Exception{long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);while(!ready.getAsBoolean()){if(System.nanoTime()>end)throw new AssertionError("Native policy retirement timed out");Thread.sleep(2);}}
    private static void assertRetired(Fixture fixture,UUID source)throws Exception{
        var failure=assertThrows(ExecutionException.class,()->get(fixture.service.getView(source)));
        assertEquals(Code.NOT_FOUND,assertInstanceOf(ReplayStorageService.StorageException.class,failure.getCause()).code());
    }
    private static String sha(Path path)throws Exception{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)));}
    private static void denied(CompletableFuture<ReplayStorageService.WritePermit> future)throws Exception {
        try{var unexpected=get(future);unexpected.close();get(unexpected.closedFuture());fail("Configured protected KEEP pressure must deny the new recording before capture");}
        catch(ExecutionException failure){var storage=assertInstanceOf(ReplayStorageService.StorageException.class,failure.getCause());assertEquals(Code.QUOTA_REACHED,storage.code());}
    }
    private final class Fixture implements AutoCloseable {
        final Path root;final TestClock clock=new TestClock();final ByteBudget budget=new ByteBudget(EprjLimits.DEFAULT.managedBytes());final ReplayStorageService service;
        Fixture(String name)throws Exception{this(name,ManagedFileAccess.FaultHook.NONE);}
        Fixture(String name,ManagedFileAccess.FaultHook fault)throws Exception{Assumptions.assumeTrue(ManagedFileAccess.supported(),"Windows native guard fixture");root=directory.resolve(name);clock.at(100*DAY);service=new ReplayStorageService(root,budget,clock,new ManagedFileAccess(root,fault),new StorageLeaseRegistry());System.out.println("RETENTION_FIXTURE_ROOT="+root);System.out.println("RETENTION_FIXTURE_PARENT="+directory);}
        Match match(int paddingFrames)throws Exception{return match(UUID.randomUUID(),paddingFrames,0);}
        Match match(UUID source,int paddingFrames,int segment)throws Exception{
            UUID recording=UUID.randomUUID();var permit=get(service.beginWrite(recording,source,MIB));Path path=permit.path();long last;
            try(var writer=new EprjJournalWriter(path,new Header(recording,clock.millis(),774,1),EprjLimits.DEFAULT,EprjJournalWriter.FaultInjector.NONE,budget,permit.createJournalIo())){last=append(writer,source,paddingFrames,segment);writer.commit(Reason.MANUAL);}
            get(service.publishWrite(permit,new ReplayStorageService.ClosedSegment(Reason.MANUAL)));permit.close();get(permit.closedFuture());for(Role role:List.of(Role.JOURNAL,Role.INDEX,Role.MANIFEST))preserve(root.resolve("temp").resolve(role.fileName(recording)));
            var part=new MatchManifest.SegmentRef(recording,source,recording+".eprj",segment*1000L,last,segment*100L+1,segment*100L+paddingFrames+3,false,"SCRIPTED_QA");var segments=new ArrayList<MatchManifest.SegmentRef>();
            try(var prior=get(service.getView(source))){if(prior.value().grouping()!=null)segments.addAll(prior.value().grouping().segments());}segments.add(part);
            var grouping=new MatchManifest(source,segment+1,"SCRIPTED_QA",List.of(),segments,false,"Native retention fixture; no live match claim");get(service.saveGrouping(grouping));return new Match(recording,source,path,grouping);
        }
        long revision(UUID source)throws Exception{try(var view=get(service.getView(source))){return view.value().revision();}}
        void preserve(Path source)throws Exception{Path inputs=Files.createDirectories(directory.resolve("expected-sources").resolve(root.getFileName().toString()));Files.copy(source,inputs.resolve(source.getFileName()),StandardCopyOption.COPY_ATTRIBUTES);}
        String reason(UUID source)throws Exception{try(var view=get(service.getView(source))){return view.value().reason();}}
        long physicalBytes(UUID recording)throws Exception{long sum=0;for(Role role:List.of(Role.JOURNAL,Role.INDEX,Role.MANIFEST)){Path file=root.resolve("temp").resolve(role.fileName(recording));if(Files.exists(file))sum+=Files.size(file);}return sum;}
        public void close()throws Exception{service.close();waitFor(()->{var state=service.diagnostics();return state.permits()==0&&state.retirements()==0&&state.active()==0&&state.queued()==0&&budget.used()==0;});assertEquals(0,budget.used());assertEquals(0,service.diagnostics().nativeHandles());}
    }
    private static long append(EprjJournalWriter writer,UUID source,int paddingFrames,int segment)throws IOException {
        long time=segment*1000L,seq=segment*100L;var epoch=new EpochBegin(1,"minecraft:overworld",0,64,0,Reason.MANUAL,null);long frame=0;
        writer.append(new Frame(frame++,time,FrameType.META,true,new Meta(META)));
        writer.append(new Frame(frame++,time,FrameType.EPOCH_BEGIN,true,new EventBatch(FrameType.EPOCH_BEGIN,List.of(new TimedEvent(new Stamp(time,++seq,seq),epoch)))));
        writer.append(new Frame(frame++,time+1,FrameType.MATCH_ROUND_EVENTS,true,new EventBatch(FrameType.MATCH_ROUND_EVENTS,List.of(new TimedEvent(new Stamp(time+1,++seq,seq),new MatchRoundEvent(MatchSignal.MATCH_START,source,null,1L,"qa",1,"qa",SignalSource.MANUAL,1,List.of(),Outcome.UNKNOWN,Reason.MANUAL))))));
        var random=new Random(0x5eedL+segment);for(int i=0;i<paddingFrames;i++){byte[] bytes=new byte[16384];random.nextBytes(bytes);long at=time+i+2;writer.append(new Frame(frame++,at,FrameType.VISUAL_EVENTS,false,new EventBatch(FrameType.VISUAL_EVENTS,List.of(new TimedEvent(new Stamp(at,++seq,seq),new VisualEvent(VisualScope.EPOCH,null,null,1L,new VisualAttachment("expertpvp:retention_fixture",1,new OpaqueVisual(new Bytes(bytes)))))))));}
        long end=time+paddingFrames+2;writer.append(new Frame(frame,end,FrameType.MATCH_ROUND_EVENTS,true,new EventBatch(FrameType.MATCH_ROUND_EVENTS,List.of(new TimedEvent(new Stamp(end,++seq,seq),new MatchRoundEvent(MatchSignal.MATCH_END,source,null,1L,"qa",1,"qa",SignalSource.MANUAL,1,List.of(),Outcome.UNKNOWN,Reason.MANUAL))))));return end;
    }
    @Test void defaultsRemainDeleteAfterReviewWithOptionalSevenTwentyTwoGiB() {
        var config=new ModuleSettings();assertEquals(ModuleSettings.Retention.DELETE_AFTER_REVIEW,config.retention);config.retention=ModuleSettings.Retention.KEEP_TEMP;var policy=ReplayRetention.Policy.from(config);assertEquals(7,policy.days());assertEquals(20,policy.count());assertEquals(2L*1024*1024*1024,policy.bytes());
    }
    @Test void actualTwentyOneRecentLogicalMatchesPruneExactlyTheOldestToTwenty()throws Exception {
        try(var fixture=new Fixture("count21")){
            var matches=new ArrayList<Match>();var hashes=new HashMap<UUID,String>();for(int i=0;i<21;i++){fixture.clock.at(100*DAY+i*1000L);var match=fixture.match(0);matches.add(match);hashes.put(match.recording(),sha(match.journal()));}
            var result=get(fixture.service.cleanup(keep(20,2L*1024*1024*1024)));assertEquals(Code.OK,result.code());assertFalse(Files.exists(matches.getFirst().journal()));assertRetired(fixture,matches.getFirst().source());
            for(int i=1;i<matches.size();i++)assertEquals(hashes.get(matches.get(i).recording()),sha(matches.get(i).journal()));assertEquals(20,matches.stream().filter(match->Files.exists(match.journal())).count());
        }
    }
    @Test void unreviewedDefaultDoesNotAcquireTtlOrCountExpiryEvenForTwentyOneAncientMatches()throws Exception {
        try(var fixture=new Fixture("default-no-ttl")){
            var matches=new ArrayList<Match>();for(int i=0;i<21;i++){fixture.clock.at(DAY+i);matches.add(fixture.match(0));}fixture.clock.at(1000*DAY);var report=get(fixture.service.cleanup(DEFAULT));assertEquals(0,report.filesDeleted());assertEquals(0,report.pending());for(var match:matches)assertTrue(Files.exists(match.journal()));
        }
    }
    @Test void ttlExpiresAtSevenDaysButRollbackDoesNotAgeFutureAndCountStillApplies()throws Exception {
        try(var fixture=new Fixture("ttl-boundary")){
            fixture.clock.at(0);var old=fixture.match(0);String oldHash=sha(old.journal());fixture.clock.at(7*DAY-1);get(fixture.service.cleanup(keep(20,2L*1024*1024*1024)));assertEquals(oldHash,sha(old.journal()));fixture.clock.at(7*DAY);get(fixture.service.cleanup(keep(20,2L*1024*1024*1024)));assertFalse(Files.exists(old.journal()));
        }
        try(var fixture=new Fixture("rollback-count")){
            fixture.clock.at(20*DAY);var first=fixture.match(0);fixture.clock.at(21*DAY);var second=fixture.match(0);String secondHash=sha(second.journal());fixture.clock.at(DAY);get(fixture.service.cleanup(keep(20,MIB)));assertTrue(Files.exists(first.journal()));assertEquals(secondHash,sha(second.journal()));
            get(fixture.service.cleanup(keep(1,MIB)));assertFalse(Files.exists(first.journal()));assertEquals(secondHash,sha(second.journal()));
        }
    }
    @Test void actualBytePressureWorksAfterRollbackWithoutAllocatingTwoGiB()throws Exception {
        try(var fixture=new Fixture("rollback-bytes")){
            fixture.clock.at(20*DAY);var oldest=fixture.match(40);fixture.clock.at(21*DAY);var newest=fixture.match(40);assertTrue(fixture.physicalBytes(oldest.recording())<MIB);assertTrue(fixture.physicalBytes(newest.recording())<MIB);assertTrue(fixture.physicalBytes(oldest.recording())+fixture.physicalBytes(newest.recording())>MIB);String hash=sha(newest.journal());
            fixture.clock.at(DAY);get(fixture.service.cleanup(keep(20,MIB)));assertFalse(Files.exists(oldest.journal()));assertEquals(hash,sha(newest.journal()));assertTrue(fixture.physicalBytes(newest.recording())<=MIB);
        }
    }
    @Test void sharedPhysicalBytesCountOnceAndOneLogicalMatchCanHaveThreeSegments()throws Exception {
        try(var fixture=new Fixture("shared-physical")){
            var match=fixture.match(40);UUID alias=UUID.randomUUID();get(fixture.service.saveGrouping(new MatchManifest(alias,1,"SCRIPTED_ALIAS",List.of(),match.grouping().segments(),false,"Same physical recording")));String hash=sha(match.journal());assertTrue(fixture.physicalBytes(match.recording())<MIB&&fixture.physicalBytes(match.recording())*2>MIB);
            var report=get(fixture.service.cleanup(keep(20,MIB)));assertEquals(0,report.filesDeleted());assertEquals(hash,sha(match.journal()));assertNotEquals("REPLAY_REFERENCE_REMOVED",fixture.reason(match.source()));assertNotEquals("REPLAY_REFERENCE_REMOVED",fixture.reason(alias));
        }
        try(var fixture=new Fixture("logical-three-segments")){
            UUID logical=UUID.randomUUID();var matches=new ArrayList<Match>();for(int i=0;i<3;i++)matches.add(fixture.match(logical,0,i));get(fixture.service.cleanup(keep(1,MIB)));for(var match:matches)assertTrue(Files.exists(match.journal()));try(var view=get(fixture.service.getView(logical))){assertEquals(3,view.value().recordings().size());}
        }
    }
    @Test void savedPinnedAndSharedProtectedGroupingSurviveAutomaticAgeCountAndBytes()throws Exception {
        try(var fixture=new Fixture("protected")){
            fixture.clock.at(DAY);var saved=fixture.match(40);get(fixture.service.save(saved.source(),fixture.revision(saved.source())));Path savedPath=fixture.root.resolve("saved").resolve(saved.recording()+".eprj");String savedHash=sha(savedPath);
            fixture.clock.at(2*DAY);var pinned=fixture.match(40);get(fixture.service.setPinned(pinned.source(),fixture.revision(pinned.source()),true));String pinnedHash=sha(pinned.journal());UUID alias=UUID.randomUUID();get(fixture.service.saveGrouping(new MatchManifest(alias,1,"SCRIPTED_ALIAS",List.of(),pinned.grouping().segments(),false,"Shared physical pin")));get(fixture.service.setPinned(alias,fixture.revision(alias),true));
            fixture.clock.at(100*DAY);get(fixture.service.cleanup(keep(1,MIB)));assertEquals(savedHash,sha(savedPath));assertEquals(pinnedHash,sha(pinned.journal()));try(var view=get(fixture.service.getView(pinned.source()))){assertTrue(view.value().pinned());}try(var view=get(fixture.service.getView(alias))){assertTrue(view.value().pinned());}
        }
    }
    @Test void olderReadLeaseDoesNotStarveLaterEligibleExpiredFile()throws Exception {leasedOldest(false);}
    @Test void olderReviewLeaseDoesNotStarveLaterEligibleExpiredFile()throws Exception {leasedOldest(true);}
    private void leasedOldest(boolean reviewInsteadOfRead)throws Exception {
        try(var fixture=new Fixture(reviewInsteadOfRead?"review-skip":"read-skip")){
            fixture.clock.at(DAY);var protectedMatch=fixture.match(0);fixture.clock.at(2*DAY);var eligible=fixture.match(0);String protectedHash=sha(protectedMatch.journal());var read=reviewInsteadOfRead?null:get(fixture.service.acquireRead(protectedMatch.recording()));var review=reviewInsteadOfRead?get(fixture.service.acquireReview(protectedMatch.source())):null;
            try{fixture.clock.at(100*DAY);get(fixture.service.cleanup(keep(20,MIB)));assertEquals(protectedHash,sha(protectedMatch.journal()));assertFalse(Files.exists(eligible.journal()),"A held oldest file is ineligible; it must not block deletion of a later expired unprotected file");}
            finally{if(read!=null){read.close();get(read.closedFuture());}if(review!=null){review.close();get(review.closedFuture());}}
        }
    }
    @Test void olderActiveWriterDoesNotStarveLaterEligibleExpiredFile()throws Exception {
        try(var fixture=new Fixture("writer-skip")){
            fixture.clock.at(DAY);UUID id=UUID.randomUUID(),source=UUID.randomUUID();var permit=get(fixture.service.beginWrite(id,source,MIB));var writer=new EprjJournalWriter(permit.path(),new Header(id,DAY,774,1),EprjLimits.DEFAULT,EprjJournalWriter.FaultInjector.NONE,fixture.budget,permit.createJournalIo());append(writer,source,0,0);Path part=fixture.root.resolve("temp").resolve(id+".eprj.part");String before=sha(part);
            try{fixture.clock.at(2*DAY);var eligible=fixture.match(0);fixture.clock.at(100*DAY);get(fixture.service.cleanup(keep(20,MIB)));assertEquals(before,sha(part));assertFalse(Files.exists(eligible.journal()),"An active writer is protected, while the later unleased expired match is eligible");}
            finally{writer.close();permit.close();get(permit.closedFuture());}
        }
    }
    @Test void olderRecoveryCandidateAndRecoveredPrefixDoNotStarveLaterEligibleExpiredFile()throws Exception {
        try(var fixture=new Fixture("recovery-skip")){
            fixture.clock.at(DAY);UUID id=UUID.randomUUID(),source=UUID.randomUUID();var permit=get(fixture.service.beginWrite(id,source,MIB));try(var writer=new EprjJournalWriter(permit.path(),new Header(id,DAY,774,1),EprjLimits.DEFAULT,EprjJournalWriter.FaultInjector.NONE,fixture.budget,permit.createJournalIo())){append(writer,source,0,0);}permit.close();get(permit.closedFuture());get(fixture.service.discover());
            long revision;try(var view=get(fixture.service.getView(source))){revision=view.recordings().getFirst().revision();}var recovered=get(fixture.service.recover(id,revision));Path original=fixture.root.resolve("temp").resolve(id+".eprj.part");String hash=sha(original);Path recoveredFile;
            try(var view=get(fixture.service.getView(recovered.viewId()))){recoveredFile=fixture.root.resolve("temp").resolve(view.value().recordings().getFirst()+".eprj");}String recoveredHash=sha(recoveredFile);
            fixture.clock.at(2*DAY);var eligible=fixture.match(0);fixture.clock.at(100*DAY);get(fixture.service.cleanup(keep(20,MIB)));assertEquals(hash,sha(original));assertEquals(recoveredHash,sha(recoveredFile));assertFalse(Files.exists(eligible.journal()),"Protected recovery entries must not block an unrelated expired unleased match");
        }
    }
    @Test void partialCleanupRetainsTruthfulPendingAndRetryDoesNotTouchRawStats()throws Exception {
        AtomicBoolean armed=new AtomicBoolean(),fail=new AtomicBoolean(true);try(var fixture=new Fixture("partial",(operation,path)->{if(armed.get()&&operation==ManagedFileAccess.Operation.BEFORE_DELETE&&path.getFileName().toString().endsWith(".idx")&&fail.get())throw new IOException("Owned index unlink fault");})){
            fixture.clock.at(DAY);var match=fixture.match(0);var before=new HashMap<Path,String>();for(Role role:List.of(Role.JOURNAL,Role.INDEX,Role.MANIFEST)){Path file=fixture.root.resolve("temp").resolve(role.fileName(match.recording()));before.put(file,sha(file));}
            Path raw=directory.resolve("raw-combat-preserved.json");Files.writeString(raw,"OWN RAW STATS SENTINEL");String rawHash=sha(raw);fixture.clock.at(100*DAY);armed.set(true);var partial=get(fixture.service.cleanup(keep(20,MIB)));assertEquals(Code.DELETE_PENDING,partial.code());assertTrue(partial.pending()>0);assertTrue(partial.filesDeleted()>0);assertNotEquals("DELETED",fixture.reason(match.source()));assertTrue(before.keySet().stream().anyMatch(Files::exists));for(var item:before.entrySet())if(Files.exists(item.getKey()))assertEquals(item.getValue(),sha(item.getKey()));
            fail.set(false);get(fixture.service.cleanup(keep(20,MIB)));for(Path file:before.keySet())assertFalse(Files.exists(file));assertRetired(fixture,match.source());var repeated=get(fixture.service.cleanup(keep(20,MIB)));assertEquals(0,repeated.filesDeleted());assertEquals(0,repeated.pending());assertEquals(rawHash,sha(raw));
        }
    }
    @Test void activeWriterRecoveryCandidateAndRecoveredPartialRemainProtected()throws Exception {
        try(var fixture=new Fixture("writer-and-recovery")){
            fixture.clock.at(DAY);UUID id=UUID.randomUUID(),source=UUID.randomUUID();var permit=get(fixture.service.beginWrite(id,source,MIB));var writer=new EprjJournalWriter(permit.path(),new Header(id,DAY,774,1),EprjLimits.DEFAULT,EprjJournalWriter.FaultInjector.NONE,fixture.budget,permit.createJournalIo());append(writer,source,0,0);Path part=fixture.root.resolve("temp").resolve(id+".eprj.part");String partHash=sha(part);
            try{fixture.clock.at(100*DAY);get(fixture.service.cleanup(keep(1,MIB)));assertEquals(partHash,sha(part));assertEquals(0,get(fixture.service.discover()));}
            finally{writer.close();permit.close();get(permit.closedFuture());}
            assertEquals(1,get(fixture.service.discover()));long revision;try(var view=get(fixture.service.getView(source))){revision=view.recordings().getFirst().revision();assertEquals(Publication.RECOVERY_CANDIDATE,view.recordings().getFirst().publication());}
            var recovered=get(fixture.service.recover(id,revision));Path recoveredFile;try(var view=get(fixture.service.getView(recovered.viewId()))){var read=get(fixture.service.acquireRead(view.value().recordings().getFirst()));assertEquals(Publication.RECOVERED_PARTIAL,read.publication());recoveredFile=read.path();read.close();get(read.closedFuture());}
            String recoveredHash=sha(recoveredFile);fixture.clock.at(1000*DAY);get(fixture.service.cleanup(keep(1,MIB)));assertEquals(partHash,sha(part));assertEquals(recoveredHash,sha(recoveredFile));
        }
    }
    @Test void realAggregateQuotaFailureLeavesSavedDataAndOwnedPrefixIntact()throws Exception {
        try(var fixture=new Fixture("quota-saved")){
            var saved=fixture.match(0);get(fixture.service.save(saved.source(),fixture.revision(saved.source())));Path savedFile=fixture.root.resolve("saved").resolve(saved.recording()+".eprj");String hash=sha(savedFile);UUID id=UUID.randomUUID(),source=UUID.randomUUID();var permit=get(fixture.service.beginWrite(id,source,700));
            try(var writer=new EprjJournalWriter(permit.path(),new Header(id,fixture.clock.millis(),774,1),EprjLimits.DEFAULT,EprjJournalWriter.FaultInjector.NONE,fixture.budget,permit.createJournalIo())){
                var failure=assertThrows(EprjException.class,()->{append(writer,source,0,0);writer.commit(Reason.MANUAL);});assertEquals("FILE_LIMIT",failure.code());assertEquals(EprjJournalWriter.Status.QUOTA_REACHED,writer.status());assertFalse(Files.exists(fixture.root.resolve("temp").resolve(id+".json")));
            }finally{permit.close();get(permit.closedFuture());}
            assertEquals(hash,sha(savedFile));Path part=fixture.root.resolve("temp").resolve(id+".eprj.part"),unpublished=fixture.root.resolve("temp").resolve(id+".eprj");assertTrue(Files.exists(part)||Files.exists(unpublished),"Quota failure preserves owned unpublished data, whether failure preceded or followed the non-replacing rename");get(fixture.service.cleanup(keep(1,MIB)));assertEquals(hash,sha(savedFile));
        }
    }
    @Test void protectedKeepByteAllowanceDeniesNewReservationDespiteAvailableDiskAndPreservesSaved()throws Exception {
        try(var fixture=new Fixture("keep-byte-admission")){
            var saved=fixture.match(0);get(fixture.service.save(saved.source(),fixture.revision(saved.source())));Path savedFile=fixture.root.resolve("saved").resolve(saved.recording()+".eprj");String savedHash=sha(savedFile);
            var pinned=fixture.match(40);get(fixture.service.setPinned(pinned.source(),fixture.revision(pinned.source()),true));String pinnedHash=sha(pinned.journal());assertTrue(fixture.physicalBytes(pinned.recording())>MIB/2);assertTrue(Files.getFileStore(fixture.root).getUsableSpace()>4*MIB,"Fixture requires free disk; this is configured quota pressure, not actual disk exhaustion");
            fixture.service.configureRetention(keep(20,MIB));denied(fixture.service.beginWrite(UUID.randomUUID(),UUID.randomUUID(),MIB));assertEquals(savedHash,sha(savedFile));assertEquals(pinnedHash,sha(pinned.journal()));
        }
    }
    @Test void twentyProtectedLogicalMatchesDenyNewSourceButAllowExistingMatchSegment()throws Exception {
        try(var fixture=new Fixture("keep-count-admission")){
            var matches=new ArrayList<Match>();var hashes=new HashMap<UUID,String>();for(int i=0;i<20;i++){fixture.clock.at(100*DAY+i);var match=fixture.match(0);matches.add(match);hashes.put(match.recording(),sha(match.journal()));get(fixture.service.setPinned(match.source(),fixture.revision(match.source()),true));}
            fixture.service.configureRetention(keep(20,2L*1024*1024*1024));denied(fixture.service.beginWrite(UUID.randomUUID(),UUID.randomUUID(),MIB));
            var continuation=get(fixture.service.beginWrite(UUID.randomUUID(),matches.getFirst().source(),MIB));continuation.close();get(continuation.closedFuture());for(var match:matches)assertEquals(hashes.get(match.recording()),sha(match.journal()));try(var view=get(fixture.service.getView(matches.getFirst().source()))){assertEquals(2,view.value().recordings().size());assertTrue(view.value().pinned());}
        }
    }
    @Test void deniedUnsavedContinuationCannotDeleteItsOwnEarlierSegment()throws Exception {
        try(var fixture=new Fixture("continuation-no-self-delete")){
            var original=fixture.match(40);String expected=sha(original.journal());fixture.service.configureRetention(keep(20,MIB));denied(fixture.service.beginWrite(UUID.randomUUID(),original.source(),MIB));assertEquals(expected,sha(original.journal()));
            try(var view=get(fixture.service.getView(original.source()))){assertFalse(view.value().deleteRequested());assertNotEquals("DELETED",view.value().reason());assertEquals(List.of(original.recording()),view.value().recordings());}
        }
    }
    @Test void savedContinuationBypassesUnrelatedPinnedTempPressureWithoutDeletingIt()throws Exception {
        try(var fixture=new Fixture("saved-continuation-over-temp")){
            var saved=fixture.match(0);get(fixture.service.save(saved.source(),fixture.revision(saved.source())));Path savedPath=fixture.root.resolve("saved").resolve(saved.recording()+".eprj");String savedHash=sha(savedPath);
            var first=fixture.match(40);var second=fixture.match(40);get(fixture.service.setPinned(first.source(),fixture.revision(first.source()),true));get(fixture.service.setPinned(second.source(),fixture.revision(second.source()),true));String firstHash=sha(first.journal()),secondHash=sha(second.journal());assertTrue(fixture.physicalBytes(first.recording())+fixture.physicalBytes(second.recording())>MIB);
            fixture.service.configureRetention(keep(20,MIB));var continuation=get(fixture.service.beginWrite(UUID.randomUUID(),saved.source(),MIB));continuation.close();get(continuation.closedFuture());assertEquals(savedHash,sha(savedPath));assertEquals(firstHash,sha(first.journal()));assertEquals(secondHash,sha(second.journal()));
            try(var view=get(fixture.service.getView(saved.source()))){assertTrue(view.value().saved());assertEquals(2,view.value().recordings().size());}
        }
    }
}
