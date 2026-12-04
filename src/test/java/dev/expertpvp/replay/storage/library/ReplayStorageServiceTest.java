package dev.expertpvp.replay.storage.library;

import dev.expertpvp.modules.*;
import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.storage.*;
import dev.expertpvp.replay.storage.fs.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.io.IOException;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static dev.expertpvp.replay.storage.library.StorageModel.*;
import static org.junit.jupiter.api.Assertions.*;

/** Source-aware native service tests. These do not replace P5's client/UI/privacy/child-kill acceptance. */
final class ReplayStorageServiceTest {
    @TempDir Path temporary;
    private static final String META="{\"gameVersion\":\"1.21.11\",\"modVersion\":\"0.3.0-alpha.1\",\"formatFeatures\":[\"payload-schema-1\"],\"dictionaryVersion\":1,\"capturePolicy\":\"CLIENT_OBSERVED_BOUNDED\",\"privacyFlags\":{\"recordChat\":false,\"recordTokens\":false,\"recordHiddenInventories\":false,\"uploadTelemetry\":false}}";
    private static final ReplayRetention.Policy DEFAULT=new ReplayRetention.Policy(ModuleSettings.Retention.DELETE_AFTER_REVIEW,7,20,2L*1024*1024*1024);
    private record Fixture(UUID recording,UUID source,MatchManifest manifest){}

    @Test void constructorAndRetentionPreferencesDoNotStartIoThreadsOrDirectories()throws Exception{
        Path root=temporary.resolve("unused-replays");var budget=new ByteBudget(EprjLimits.DEFAULT.managedBytes());
        try(var scope=new ServiceScope(root,budget)){var service=scope.service;
            service.configureRetention(DEFAULT);assertFalse(service.diagnostics().workerStarted());assertEquals(0,service.diagnostics().nativeHandles());assertFalse(Files.exists(root));assertEquals(0,budget.used());
            assertFailure(Code.QUOTA_REACHED,service.beginWrite(UUID.randomUUID(),UUID.randomUUID(),63));assertFalse(Files.exists(root));
        }
    }

    @Test @Timeout(30) void realManagedWriterPublishesThenReaderDelaysExplicitDeletionUntilPhysicalRelease()throws Exception{
        nativePlatform();Path root=temporary.resolve("replays");var budget=new ByteBudget(EprjLimits.DEFAULT.managedBytes());
        try(var scope=new ServiceScope(root,budget)){var service=scope.service;
            service.configureRetention(DEFAULT);Fixture fixture=fixture(service,true);var read=await(service.acquireRead(fixture.recording));String before=sha(read.path());
            long revision=revision(service,fixture.source);var deletion=await(service.delete(fixture.source,revision));assertEquals(Code.DELETE_PENDING,deletion.code());assertEquals(before,sha(read.path()));
            read.close();await(read.closedFuture());try(var page=await(service.listPage(null))){assertNotNull(page.value());}
            assertFalse(Files.exists(root.resolve("temp").resolve(fixture.recording+".eprj")));assertTrue(read.confirmedClosed());
        }
        assertEquals(0,budget.used());
    }

    @Test @Timeout(30) void actualReviewOwnershipAndReadLeaseBothOutliveChildScreenTransfers()throws Exception{
        nativePlatform();Path root=temporary.resolve("replays");
        try(var scope=new ServiceScope(root,new ByteBudget(EprjLimits.DEFAULT.managedBytes()))){var service=scope.service;
            service.configureRetention(DEFAULT);Fixture fixture=fixture(service,true);var review=await(service.acquireReview(fixture.source));var read=await(service.acquireRead(fixture.recording));
            // A child view keeps these same owners; merely rendering another screen calls neither close nor dismiss.
            await(service.cleanup(DEFAULT));assertTrue(Files.exists(read.path()));
            review.dismiss();await(review.closedFuture());assertTrue(Files.exists(read.path()),"Review dismissal cannot outrun the reader");
            read.close();await(read.closedFuture());try(var ignored=await(service.listPage(null))){}
            assertFalse(Files.exists(root.resolve("temp").resolve(fixture.recording+".eprj")));
        }
    }

    @Test @Timeout(30) void saveProtectsBeforeRelocationAndExplicitUserDeleteCanRemoveSavedFiles()throws Exception{
        nativePlatform();Path root=temporary.resolve("replays");
        try(var scope=new ServiceScope(root,new ByteBudget(EprjLimits.DEFAULT.managedBytes()))){var service=scope.service;
            service.configureRetention(DEFAULT);Fixture fixture=fixture(service,true);var read=await(service.acquireRead(fixture.recording));String expected=sha(read.path());
            assertEquals(Code.PROTECTED_PENDING_MOVE,await(service.save(fixture.source,revision(service,fixture.source))).code());
            await(service.cleanup(DEFAULT));assertEquals(expected,sha(read.path()));read.close();await(read.closedFuture());
            var savedRead=await(service.acquireRead(fixture.recording));assertEquals(root.resolve("saved").resolve(fixture.recording+".eprj"),savedRead.path());assertEquals(expected,sha(savedRead.path()));savedRead.close();await(savedRead.closedFuture());
            assertEquals(Code.DELETED,await(service.delete(fixture.source,revision(service,fixture.source))).code());assertFalse(Files.exists(root.resolve("saved").resolve(fixture.recording+".eprj")));
        }
    }

    @Test @Timeout(30) void persistedSharedGroupingPreventsDeletingAnotherViewsRecording()throws Exception{
        nativePlatform();Path root=temporary.resolve("replays");
        try(var scope=new ServiceScope(root,new ByteBudget(EprjLimits.DEFAULT.managedBytes()))){var service=scope.service;
            Fixture fixture=fixture(service,true);UUID other=UUID.randomUUID();var grouping=new MatchManifest(other,1,"MERGED",fixture.manifest.rounds(),fixture.manifest.segments(),false,"QA_SHARED_REFERENCE");await(service.saveGrouping(grouping));
            var deletion=await(service.delete(fixture.source,revision(service,fixture.source)));assertEquals(Code.OK,deletion.code());assertTrue(deletion.message().contains("shared"));assertTrue(Files.exists(root.resolve("temp").resolve(fixture.recording+".eprj")));
            assertEquals(Code.SAVED,await(service.save(other,revision(service,other))).code());assertTrue(Files.exists(root.resolve("saved").resolve(fixture.recording+".eprj")));
        }
    }

    @Test @Timeout(30) void catalogHistoryIsCompactedAndTerminalDirectoriesLeavePaging()throws Exception{
        nativePlatform();Path root=temporary.resolve("replays");
        try(var scope=new ServiceScope(root,new ByteBudget(EprjLimits.DEFAULT.managedBytes()))){var service=scope.service;Fixture fixture=fixture(service,true);
            assertEquals(Code.OK,await(service.setPinned(fixture.source,revision(service,fixture.source),true)).code());
            assertEquals(Code.OK,await(service.setPinned(fixture.source,revision(service,fixture.source),false)).code());
            assertEquals(1,revisionLeaves(root.resolve("matches").resolve(fixture.source.toString())));assertEquals(1,revisionLeaves(root.resolve("catalog").resolve(fixture.recording.toString())));
            try(var page=await(service.listPage(null))){assertTrue(page.value().entries().stream().anyMatch(entry->entry.id().equals(fixture.source)));}
            assertEquals(Code.DELETED,await(service.delete(fixture.source,revision(service,fixture.source))).code());
            assertFalse(Files.exists(root.resolve("matches").resolve(fixture.source.toString())));assertFalse(Files.exists(root.resolve("catalog").resolve(fixture.recording.toString())));
            try(var page=await(service.listPage(null))){assertTrue(page.value().entries().stream().noneMatch(entry->entry.id().equals(fixture.source)));}
            assertFailure(Code.NOT_FOUND,service.getView(fixture.source));
        }
    }

    @Test @Timeout(30) void activePartIsPreservedAndDiscoveryCreatesSeparateRecoveredPartialWithoutChangingOriginal()throws Exception{
        nativePlatform();Path root=temporary.resolve("replays");UUID id=UUID.randomUUID(),source=UUID.randomUUID();
        try(var scope=new ServiceScope(root,new ByteBudget(EprjLimits.DEFAULT.managedBytes()))){var service=scope.service;
            service.configureRetention(DEFAULT);
            var permit=await(service.beginWrite(id,source,1024*1024));
            try(var writer=new EprjJournalWriter(permit.path(),new Header(id,0,774,1),EprjLimits.DEFAULT,EprjJournalWriter.FaultInjector.NONE,new ByteBudget(EprjLimits.DEFAULT.managedBytes()),permit.createJournalIo())){
                append(writer);Path part=root.resolve("temp").resolve(id+".eprj.part");String before=sha(part);
                assertEquals(0,await(service.discover()));var review=await(service.acquireReview(source));review.dismiss();await(review.closedFuture());await(service.cleanup(DEFAULT));assertEquals(before,sha(part));
            }
            permit.close();await(permit.closedFuture());assertEquals(1,await(service.discover()));
            long recordingRevision;try(var snapshot=await(service.getView(source))){recordingRevision=snapshot.recordings().getFirst().revision();assertEquals(Publication.RECOVERY_CANDIDATE,snapshot.recordings().getFirst().publication());}
            Path original=root.resolve("temp").resolve(id+".eprj.part");String before=sha(original);var recovered=await(service.recover(id,recordingRevision));assertEquals(Code.OK,recovered.code());assertEquals(before,sha(original));
            try(var snapshot=await(service.getView(recovered.viewId()))){UUID recoveredId=snapshot.value().recordings().getFirst();assertNotEquals(id,recoveredId);var read=await(service.acquireRead(recoveredId));assertEquals(Publication.RECOVERED_PARTIAL,read.publication());var prefix=EprjJournalReader.scanPrefix(read.path(),EprjLimits.DEFAULT);assertFalse(prefix.complete());assertEquals(Files.size(read.path()),prefix.validEndOffset());read.close();await(read.closedFuture());}
        }
    }

    @Test @Timeout(30) void changedManagedBytesAreRejectedWithoutDeletingTheChangedObject()throws Exception{
        nativePlatform();Path root=temporary.resolve("replays");
        try(var scope=new ServiceScope(root,new ByteBudget(EprjLimits.DEFAULT.managedBytes()))){var service=scope.service;
            Fixture fixture=fixture(service,true);Path path=root.resolve("temp").resolve(fixture.recording+".eprj");Files.write(path,new byte[]{42},StandardOpenOption.APPEND);String changed=sha(path);
            var failure=assertThrows(ExecutionException.class,()->await(service.acquireRead(fixture.recording)));assertInstanceOf(java.io.IOException.class,failure.getCause());
            assertEquals(Code.DELETE_PENDING,await(service.delete(fixture.source,revision(service,fixture.source))).code());assertEquals(changed,sha(path));
        }
    }

    @Test @Timeout(30) void explicitDiscoveryAdoptsOnlyClosedLegacyP1AndNeverInventsSourceMatchIds()throws Exception{
        nativePlatform();Path root=temporary.resolve("replays"),saved=Files.createDirectories(root.resolve("saved"));UUID standalone=UUID.randomUUID(),bound=UUID.randomUUID(),source=UUID.randomUUID();
        for(UUID id:List.of(standalone,bound))try(var writer=new EprjJournalWriter(saved.resolve(id+".eprj"),new Header(id,0,774,1),EprjLimits.DEFAULT)){
            append(writer);
            if(id.equals(bound)){
                var events=new ArrayList<TimedEvent>();long seq=2;
                for(MatchSignal signal:List.of(MatchSignal.MATCH_START,MatchSignal.ROUND_START,MatchSignal.ROUND_END,MatchSignal.MATCH_END)){
                    Long round=signal==MatchSignal.ROUND_START||signal==MatchSignal.ROUND_END?1L:null;
                    events.add(new TimedEvent(new Stamp(seq*1000,seq,seq),new MatchRoundEvent(signal,source,round,1L,"qa-literal",1,"qa.rule",SignalSource.SYSTEM,1,List.of(),signal==MatchSignal.ROUND_END||signal==MatchSignal.MATCH_END?Outcome.WIN:Outcome.UNKNOWN,Reason.MANUAL)));seq++;
                }
                writer.append(new Frame(2,2000,FrameType.MATCH_ROUND_EVENTS,true,new EventBatch(FrameType.MATCH_ROUND_EVENTS,events)));
            }
            writer.commit(Reason.MANUAL);
        }
        Path orphan=saved.resolve(UUID.randomUUID()+".eprj.part");Files.writeString(orphan,"unclaimed-original");String orphanHash=sha(orphan);
        try(var scope=new ServiceScope(root,new ByteBudget(EprjLimits.DEFAULT.managedBytes()))){var service=scope.service;
            assertFalse(service.diagnostics().workerStarted());assertEquals(2,await(service.discover()));assertEquals(0,await(service.discover()));
            try(var known=await(service.getView(source))){assertEquals(List.of(source),known.value().sourceMatches());assertEquals(1,known.value().grouping().rounds().size());var round=known.value().grouping().rounds().getFirst();assertEquals(3000,round.startUs());assertEquals(4000L,round.endUs());assertEquals("WIN",round.outcome());}
            boolean foundStandalone=false;try(var page=await(service.listPage(null))){for(var entry:page.value().entries())try(var view=await(service.getView(entry.id()))){if(view.value().recordings().contains(standalone)){foundStandalone=true;assertTrue(view.value().sourceMatches().isEmpty());assertNull(view.value().grouping());assertTrue(view.recordings().getFirst().saved());}}}
            assertTrue(foundStandalone);var read=await(service.acquireRead(standalone));assertEquals(saved.resolve(standalone+".eprj"),read.path());read.close();await(read.closedFuture());assertEquals(orphanHash,sha(orphan));
        }
    }

    @Test @Timeout(30) void failedReadAdmissionRetainsExactNativeOwnerAndTokenUntilActualCleanupReceipt()throws Exception{
        nativePlatform();Path root=temporary.resolve("replays");AtomicBoolean armed=new AtomicBoolean(),fail=new AtomicBoolean(true);var seen=new CountDownLatch(1);
        var access=new ManagedFileAccess(root,(operation,path)->{if(armed.get()&&operation==ManagedFileAccess.Operation.BEFORE_CLOSE&&path.toString().endsWith(".eprj")&&fail.get()){seen.countDown();throw new java.io.IOException("Before actual failed-admission payload close");}});
        try(var scope=new ServiceScope(root,new ByteBudget(EprjLimits.DEFAULT.managedBytes()),access)){var service=scope.service;Fixture fixture=fixture(service,true);
            Path path=root.resolve("temp").resolve(fixture.recording+".eprj");Files.write(path,new byte[]{42},StandardOpenOption.APPEND);String changed=sha(path);armed.set(true);
            assertThrows(ExecutionException.class,()->await(service.acquireRead(fixture.recording)));assertTrue(seen.await(8,TimeUnit.SECONDS));
            assertTrue(service.diagnostics().permits()>0,"Failed admission still owns the registry token");assertTrue(service.diagnostics().nativeHandles()>0,"Exact directory/file pins remain live");
            fail.set(false);await(service.cleanup(DEFAULT));assertEquals(changed,sha(path));
            // Scope waits for actual close of the retained private owner; metadata stays conservatively CLOSE_UNCERTAIN.
        }
    }

    @Test @Timeout(25) void actualValidationReaderCloseFailureRetainsWriterAndPinsInSeparateJvm()throws Exception{
        nativePlatform();var entries=new LinkedHashSet<String>();for(Class<?> type:new Class<?>[]{StorageValidationCloseProbe.class,ReplayStorageService.class,com.google.gson.Gson.class,com.sun.jna.Pointer.class})entries.add(Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toString());
        Path log=temporary.resolve("validation-close-child.log");Process child=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java.exe").toString(),"-Xmx128m","-cp",String.join(java.io.File.pathSeparator,entries),StorageValidationCloseProbe.class.getName(),temporary.resolve("child-replays").toString()).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try{assertTrue(child.waitFor(20,TimeUnit.SECONDS),"Owned close probe timed out");assertEquals(0,child.exitValue(),()->{try{return Files.readString(log);}catch(Exception ignored){return "No child output";}});assertEquals("PASS_ACTUAL_VALIDATION_CLOSE_UNCERTAIN_RETAINS_OS_OWNER",Files.readString(log).strip());}
        finally{if(child.isAlive()){child.destroyForcibly();child.waitFor(3,TimeUnit.SECONDS);}}
    }

    @Test @Timeout(30) void bulkResultWaitsForActualReadPermitCloseAndCannotClaimExportedOnFailure()throws Exception{
        nativePlatform();Path root=temporary.resolve("replays");AtomicBoolean armed=new AtomicBoolean(),fail=new AtomicBoolean(true);var seen=new CountDownLatch(1);
        var access=new ManagedFileAccess(root,(operation,path)->{if(armed.get()&&operation==ManagedFileAccess.Operation.BEFORE_CLOSE&&path.toString().endsWith(".eprj")&&fail.get()){seen.countDown();throw new java.io.IOException("Actual bulk read native close failed");}});
        try(var scope=new ServiceScope(root,new ByteBudget(EprjLimits.DEFAULT.managedBytes()),access)){var service=scope.service;Fixture fixture=fixture(service,true);armed.set(true);
            var future=service.executeBulk(context->{context.acquireRead(fixture.recording);return "EXPORTED";});assertThrows(ExecutionException.class,()->await(future));assertTrue(seen.await(5,TimeUnit.SECONDS));assertTrue(service.diagnostics().permits()>0);assertTrue(Files.exists(root.resolve("temp").resolve(fixture.recording+".eprj")));
            fail.set(false);await(service.cleanup(DEFAULT));
        }
    }

    @Test @Timeout(30) void bulkContextCloseFailureDiscardsReturnedChargedProjection()throws Exception{
        nativePlatform();Path root=temporary.resolve("replays");var fail=new AtomicBoolean(true);var selected=new java.util.concurrent.atomic.AtomicReference<Path>();var disposed=new AtomicBoolean();var budget=new ByteBudget(EprjLimits.DEFAULT.managedBytes());
        var access=new ManagedFileAccess(root,(operation,path)->{if(operation==ManagedFileAccess.Operation.BEFORE_CLOSE&&path.equals(selected.get())&&fail.get())throw new java.io.IOException("Operation directory close failed after result construction");});
        try(var scope=new ServiceScope(root,budget,access)){var service=scope.service;
            var future=service.executeBulk(context->{selected.set(context.operationDirectory().path());var charge=budget.reserve(1024);return (AutoCloseable)()->{disposed.set(true);charge.close();};});assertThrows(ExecutionException.class,()->await(future));assertTrue(disposed.get());assertEquals(0,budget.used(),"Unreturned summary projection leaked its charge");
            fail.set(false);assertTrue(await(service.executeBulk(context->context.files().retryPendingCloses())).confirmed());
        }
    }

    @Test @Timeout(30) void activeMatchUsageProtectsLogicalIntentAndAllowsNextSegmentAfterPolicyCleanup()throws Exception{
        nativePlatform();Path root=temporary.resolve("replays");var clock=new java.time.Clock(){
            long now;public java.time.ZoneId getZone(){return java.time.ZoneOffset.UTC;}public java.time.Clock withZone(java.time.ZoneId zone){return this;}public java.time.Instant instant(){return java.time.Instant.ofEpochMilli(now);}public long millis(){return now;}
        };
        try(var scope=new ServiceScope(root,new ByteBudget(EprjLimits.DEFAULT.managedBytes()),new ManagedFileAccess(root),clock)){var service=scope.service;
            Fixture first=fixture(service,true);var usage=await(service.acquireReview(first.source));String original=sha(root.resolve("temp").resolve(first.recording+".eprj"));long before=revision(service,first.source);
            clock.now=10*86_400_000L;var policy=new ReplayRetention.Policy(ModuleSettings.Retention.KEEP_TEMP,7,20,2L*1024*1024*1024);await(service.cleanup(policy));
            try(var snapshot=await(service.getView(first.source))){assertFalse(snapshot.value().deleteRequested(),"A live match usage must protect its next-segment admission intent");assertEquals(before,snapshot.value().revision(),"Busy logical ownership cannot acquire a POLICY_CLEANUP revision");}
            var next=await(service.beginWrite(UUID.randomUUID(),first.source,1024*1024));assertNotNull(next);assertEquals(original,sha(root.resolve("temp").resolve(first.recording+".eprj")));try(var snapshot=await(service.getView(first.source))){assertFalse(snapshot.value().deleteRequested());assertEquals(2,snapshot.value().recordings().size());}
            next.close();await(next.closedFuture());usage.close();await(usage.closedFuture());
        }
    }

    @Test @Timeout(30) void logicalMatchQuotaIncludesPublishedAndReservedSegmentsInEveryRetentionMode()throws Exception{
        nativePlatform();long matchQuota=1024*1024;
        for(ModuleSettings.Retention mode:ModuleSettings.Retention.values()){
            Path root=temporary.resolve("quota-"+mode);var budget=new ByteBudget(EprjLimits.DEFAULT.managedBytes());
            try(var scope=new ServiceScope(root,budget)){var service=scope.service;
                service.configureRetention(new ReplayRetention.Policy(mode,7,20,2L*1024*1024*1024));Fixture first=fixture(service,true);
                long published=0;for(Role role:new Role[]{Role.JOURNAL,Role.INDEX,Role.MANIFEST})published=Math.addExact(published,Files.size(root.resolve("temp").resolve(role.fileName(first.recording))));
                var continuation=await(service.beginWrite(UUID.randomUUID(),first.source,matchQuota));assertEquals(matchQuota-published,continuation.quotaBytes());
                await(service.saveGrouping(first.manifest));try(var view=await(service.getView(first.source))){assertEquals(2,view.value().recordings().size(),"Grouping publication dropped an active segment reservation");}
                assertFailure(Code.QUOTA_REACHED,service.beginWrite(UUID.randomUUID(),first.source,matchQuota));continuation.close();await(continuation.closedFuture());
            }
            assertEquals(0,budget.used());
        }
    }

    @Test void diskAdmissionRetainsIndependentSafetyFloor(){
        assertEquals(ReplayStorageService.MIN_USABLE_SPACE_BYTES+300,ReplayStorageService.requiredUsableSpace(100,200));
        assertTrue(ReplayStorageService.MIN_USABLE_SPACE_BYTES>0);
    }

    private static Fixture fixture(ReplayStorageService service,boolean publish)throws Exception{
        UUID id=UUID.randomUUID(),source=UUID.randomUUID();var permit=await(service.beginWrite(id,source,1024*1024));
        try(var writer=new EprjJournalWriter(permit.path(),new Header(id,0,774,1),EprjLimits.DEFAULT,EprjJournalWriter.FaultInjector.NONE,new ByteBudget(EprjLimits.DEFAULT.managedBytes()),permit.createJournalIo())){append(writer);writer.commit(Reason.MANUAL);}
        if(publish)assertEquals(Code.OK,await(service.publishWrite(permit,new ReplayStorageService.ClosedSegment(Reason.MANUAL))).code());permit.close();await(permit.closedFuture());
        var manifest=new MatchManifest(source,1,"RECORDED",List.of(new MatchManifest.RoundRef(source,1,1000L,1000L,"UNKNOWN","qa",1)),List.of(new MatchManifest.SegmentRef(id,source,id+".eprj",1000,1000,1,1,false,"MANUAL")),false,"QA_SYNTHETIC_RECORDING");await(service.saveGrouping(manifest));return new Fixture(id,source,manifest);
    }
    private static void append(EprjJournalWriter writer)throws Exception{
        writer.append(new Frame(0,0,FrameType.META,true,new Meta(META)));writer.append(new Frame(1,1000,FrameType.EPOCH_BEGIN,true,new EventBatch(FrameType.EPOCH_BEGIN,List.of(new TimedEvent(new Stamp(1000,1,1),new EpochBegin(1,"minecraft:overworld",0,64,0,Reason.MANUAL,null))))));
    }
    private static long revision(ReplayStorageService service,UUID id)throws Exception{try(var snapshot=await(service.getView(id))){return snapshot.value().revision();}}
    private static long revisionLeaves(Path directory)throws IOException{try(var leaves=Files.list(directory)){return leaves.filter(path->path.getFileName().toString().matches("[0-9]{20}\\.json")).count();}}
    private static void nativePlatform(){Assumptions.assumeTrue(ManagedFileAccess.supported(),"Native Windows ownership fixture");}
    private static final class ServiceScope implements AutoCloseable {
        final ReplayStorageService service;
        ServiceScope(Path root,ByteBudget budget){service=new ReplayStorageService(root,budget);}
        ServiceScope(Path root,ByteBudget budget,ManagedFileAccess files){service=new ReplayStorageService(root,budget,java.time.Clock.systemUTC(),files,new StorageLeaseRegistry());}
        ServiceScope(Path root,ByteBudget budget,ManagedFileAccess files,java.time.Clock clock){service=new ReplayStorageService(root,budget,clock,files,new StorageLeaseRegistry());}
        @Override public void close()throws Exception{
            try{long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);
                while(true){var state=service.diagnostics();if(state.active()==0&&state.queued()==0&&state.retirements()==0&&state.permits()==0&&state.nativeHandles()==0)break;
                    if(System.nanoTime()>=deadline)fail("Storage failed to retire actual owners before QA TempDir cleanup: "+state);Thread.sleep(5);}
            }finally{service.close();}
        }
    }
    private static <T>T await(CompletableFuture<T> future)throws Exception{return future.get(8,TimeUnit.SECONDS);}
    private static void assertFailure(Code expected,CompletableFuture<?> future){var failure=assertThrows(ExecutionException.class,()->future.get(5,TimeUnit.SECONDS));assertInstanceOf(ReplayStorageService.StorageException.class,failure.getCause());assertEquals(expected,((ReplayStorageService.StorageException)failure.getCause()).code());}
    private static String sha(Path path)throws Exception{try(var input=Files.newInputStream(path)){return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input.readAllBytes()));}}
}
