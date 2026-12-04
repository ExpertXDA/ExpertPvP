package dev.expertpvp.replay.storage.transport;

import dev.expertpvp.replay.storage.*;
import dev.expertpvp.replay.storage.fs.*;
import dev.expertpvp.replay.storage.library.*;
import dev.expertpvp.review.*;
import dev.expertpvp.timeline.TimelineStamp;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static dev.expertpvp.replay.storage.transport.TransportModel.*;

/** Native orchestration tests; synthetic journal/summary fixtures are explicitly authored test data. */
class ReplayTransferServiceTest {
    @TempDir Path root;
    private static final UUID RECORDING=UUID.fromString("11111111-2222-4333-8444-555555555555");
    private static void windows(){org.junit.jupiter.api.Assumptions.assumeTrue(ManagedFileAccess.supported());}
    private static <T>T get(CompletableFuture<T> value)throws Exception{return value.get(15,TimeUnit.SECONDS);}
    private static void await(BooleanSupplier value)throws Exception{long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);while(!value.getAsBoolean()){if(System.nanoTime()>end)throw new AssertionError("Transfer retirement timed out");Thread.sleep(2);}}
    private Path imported(){return root.resolve("expertpvp/imported-combat");}
    private Path managed(){return root.resolve("expertpvp/replays");}
    private void assertNoStagingOperations()throws Exception{Path staging=managed().resolve("staging");if(!Files.exists(staging))return;try(var entries=Files.list(staging)){assertTrue(entries.findAny().isEmpty(),"Successful transfer retained a staging operation");}}
    private record Fixture(Path bundle,byte[] summary,byte[] notes){}
    private Fixture bundle(ByteBudget budget)throws Exception {
        Path journal=TransportFixture.journal(root.resolve("external-source"),RECORDING);Path summary=root.resolve("raw-summary.json");Files.write(summary,TransportFixture.summary());
        var source=TransportFixture.SOURCE;var notes=ReviewAnnotations.empty(source).append(new ReviewAnnotations.Edit(new TimelineStamp(40,4,4),UUID.randomUUID(),ReviewAnnotations.noteId(source,4),false,new ReviewAnnotations.Note(10,2L,null,new TimelineStamp(10,2,1),"Original private manual note")));
        Path rawNotes=root.resolve("raw-notes.json");Files.writeString(rawNotes,ReviewAnnotationCodec.encode(notes));Path bundle=root.resolve("source.eprb");
        var input=new BundleSource(TransportFixture.grouping(RECORDING),List.of(new JournalSource(journal,JournalMode.COMPLETE)),List.of(new CompanionSource(Kind.RAW_SUMMARY,source,summary),new CompanionSource(Kind.RAW_NOTES,source,rawNotes)));
        new ReplayTransport(TransportLimits.DEFAULT,budget).exportBundle(input,bundle,Privacy.ORIGINAL,root.resolve("unused"),Cancellation.NONE);return new Fixture(bundle,Files.readAllBytes(summary),Files.readAllBytes(rawNotes));
    }
    @Test void constructionAndNoOperationPreserveBothOffZeroWork()throws Exception {
        var budget=new ByteBudget(EprjLimits.DEFAULT.managedBytes());try(var storage=new ReplayStorageService(managed(),budget)){new ReplayTransferService(storage,imported());assertFalse(storage.diagnostics().workerStarted());assertEquals(0,budget.used());assertFalse(Files.exists(managed()));assertFalse(Files.exists(imported()));}
    }
    @Test @Timeout(30) void plainImportUsesNewLocalUuidSavedProtectionAndNeverTouchesSource()throws Exception {
        windows();Path source=TransportFixture.journal(root.resolve("external"),RECORDING);byte[] before=Files.readAllBytes(source);var budget=new ByteBudget(EprjLimits.DEFAULT.managedBytes());
        try(var storage=new ReplayStorageService(managed(),budget)){
            var transfer=new ReplayTransferService(storage,imported());var preview=get(transfer.inspectImport(source,Cancellation.NONE));assertEquals(Format.EPRJ,preview.format());assertEquals(1,preview.journals());assertNoStagingOperations();
            var result=get(transfer.importAndSave(source,preview.snapshotSha256(),Cancellation.NONE));assertEquals(ReplayTransferService.Status.IMPORTED_SAVED,result.status(),result.message());assertArrayEquals(before,Files.readAllBytes(source));assertNoStagingOperations();UUID local;
            try(var view=get(storage.getView(result.viewId()))){assertTrue(view.value().saved());assertEquals(result.viewId(),view.value().importNamespace());assertTrue(view.value().sourceMatches().contains(TransportFixture.SOURCE));assertTrue(view.value().companions().isEmpty());local=view.value().recordings().getFirst();assertNotEquals(RECORDING,local);}
            var permit=get(storage.acquireRead(local));try(var reader=new EprjJournalReader(permit.path(),EprjLimits.DEFAULT,budget)){assertEquals(local,reader.header().recordingId());assertEquals(EprjJournalReader.Status.READY,reader.status());}permit.close();get(permit.closedFuture());await(()->budget.used()==0);
        }
    }
    @Test void importAdmissionCountsEveryPhysicalCompanionCopy()throws Exception {
        var budget=new ByteBudget(EprjLimits.DEFAULT.managedBytes());var fixture=bundle(budget);
        try(var inspection=new ReplayTransport(TransportLimits.DEFAULT,budget).inspect(fixture.bundle(),Cancellation.NONE)){
            long journals=0,summaries=0,notes=0;for(var entry:inspection.entries())switch(entry.kind()){case JOURNAL->journals=Math.addExact(journals,entry.bytes());case RAW_SUMMARY->summaries=Math.addExact(summaries,entry.bytes());case RAW_NOTES->notes=Math.addExact(notes,entry.bytes());default->{}}
            var admitted=ReplayTransferService.importSpace(inspection);assertEquals(journals+256+summaries+notes,admitted.stagingBytes());assertEquals(summaries+notes*2,admitted.companionPublicationBytes());
        }
    }
    @Test @Timeout(30) void changedPreviewSourceAndCancelledImportNeverPublishSavedView()throws Exception {
        windows();Path source=TransportFixture.journal(root.resolve("external"),RECORDING);var budget=new ByteBudget(EprjLimits.DEFAULT.managedBytes());
        try(var storage=new ReplayStorageService(managed(),budget)){
            var transfer=new ReplayTransferService(storage,imported());var preview=get(transfer.inspectImport(source,Cancellation.NONE));byte[] changed=Files.readAllBytes(source);changed[changed.length-1]^=1;Files.write(source,changed);
            assertEquals(ReplayTransferService.Status.STALE_SOURCE,get(transfer.importAndSave(source,preview.snapshotSha256(),Cancellation.NONE)).status());assertArrayEquals(changed,Files.readAllBytes(source));
            assertEquals(ReplayTransferService.Status.CANCELLED,get(transfer.importAndSave(source,preview.snapshotSha256(),()->true)).status());try(var page=get(storage.listPage(null))){assertTrue(page.value().entries().isEmpty());}await(()->budget.used()==0);
        }
    }
    @Test @Timeout(40) void bundleCompanionsAreIsolatedAndOriginalAndPrivateExportsAreVerified()throws Exception {
        windows();var budget=new ByteBudget(EprjLimits.DEFAULT.managedBytes());var fixture=bundle(budget);byte[] source=Files.readAllBytes(fixture.bundle());Path global=Files.createDirectories(root.resolve("expertpvp/combat"));Path collision=global.resolve(TransportFixture.SOURCE+".combat.json");Files.writeString(collision,"GLOBAL SENTINEL");
        try(var storage=new ReplayStorageService(managed(),budget)){
            var transfer=new ReplayTransferService(storage,imported());var preview=get(transfer.inspectImport(fixture.bundle(),Cancellation.NONE));assertEquals(1,preview.summaries());assertEquals(1,preview.notes());var result=get(transfer.importAndSave(fixture.bundle(),preview.snapshotSha256(),Cancellation.NONE));assertEquals(ReplayTransferService.Status.IMPORTED_SAVED,result.status(),result.message());assertNoStagingOperations();Path namespace=imported().resolve(result.viewId().toString());
            assertArrayEquals(fixture.summary(),Files.readAllBytes(namespace.resolve(TransportFixture.SOURCE+".combat.json")));assertArrayEquals(fixture.notes(),Files.readAllBytes(namespace.resolve(TransportFixture.SOURCE+".imported-notes.json")));assertArrayEquals(fixture.notes(),Files.readAllBytes(namespace.resolve(TransportFixture.SOURCE+".notes.json")));assertEquals("GLOBAL SENTINEL",Files.readString(collision));
            var exportPreview=get(transfer.previewExport(result.viewId(),Cancellation.NONE));assertTrue(exportPreview.privacySupported(),exportPreview.privacyReason());assertEquals(1,exportPreview.journals());assertEquals(1,exportPreview.summaries());assertEquals(1,exportPreview.notes());
            Path original=root.resolve("normal-export.eprb");var normal=get(transfer.export(result.viewId(),exportPreview.revision(),original,Privacy.ORIGINAL,Cancellation.NONE));assertEquals(ReplayTransferService.Status.EXPORTED,normal.status(),normal.message());
            try(var inspection=new ReplayTransport(TransportLimits.DEFAULT,budget).inspect(original,Cancellation.NONE)){assertEquals(4,inspection.entries().size());assertEquals(Privacy.ORIGINAL,inspection.grouping().privacy());}
            Path privateFile=root.resolve("private-export.eprb");var privateResult=get(transfer.export(result.viewId(),exportPreview.revision(),privateFile,Privacy.HIDE_NAMES_HOST_TEXT,Cancellation.NONE));assertEquals(ReplayTransferService.Status.EXPORTED,privateResult.status(),privateResult.message());
            try(var inspection=new ReplayTransport(TransportLimits.DEFAULT,budget).inspect(privateFile,Cancellation.NONE)){assertEquals(2,inspection.entries().size());assertEquals(Privacy.HIDE_NAMES_HOST_TEXT,inspection.grouping().privacy());assertTrue(inspection.warnings().contains("RAW_SUMMARIES_AND_NOTES_OMITTED"));}
            assertArrayEquals(source,Files.readAllBytes(fixture.bundle()));assertEquals("GLOBAL SENTINEL",Files.readString(collision));long revision;try(var view=get(storage.getView(result.viewId()))){revision=view.value().revision();assertEquals(3,view.value().companions().size());}
            Path edited=root.resolve("edited-notes.json");Files.writeString(edited,"{\"schemaVersion\":1,\"sourceMatchId\":\""+TransportFixture.SOURCE+"\",\"revision\":0,\"edits\":[]}");Files.move(edited,namespace.resolve(TransportFixture.SOURCE+".notes.json"),StandardCopyOption.REPLACE_EXISTING);
            assertEquals(StorageModel.Code.DELETED,get(storage.delete(result.viewId(),revision)).code());assertFalse(Files.exists(namespace));assertEquals("GLOBAL SENTINEL",Files.readString(collision));await(()->budget.used()==0);
        }
    }
    @Test @Timeout(35) void failedImportAfterCompanionPublicationIsRolledBackByDiscovery()throws Exception {
        windows();var budget=new ByteBudget(EprjLimits.DEFAULT.managedBytes());var fixture=bundle(budget);var armed=new java.util.concurrent.atomic.AtomicBoolean();var once=new java.util.concurrent.atomic.AtomicBoolean(true);
        var files=new ManagedFileAccess(managed(),(operation,path)->{Path parent=path.getParent();if(armed.get()&&once.get()&&operation==ManagedFileAccess.Operation.BEFORE_FORCE&&path.getFileName().toString().matches("[0-9a-f-]{36}\\.json")&&parent!=null&&parent.getParent()!=null&&parent.getParent().endsWith("staging")){once.set(false);throw new java.io.IOException("Stop after companion publication");}});
        try(var storage=new ReplayStorageService(managed(),budget,java.time.Clock.systemUTC(),files,new StorageLeaseRegistry())){
            var transfer=new ReplayTransferService(storage,imported());var preview=get(transfer.inspectImport(fixture.bundle(),Cancellation.NONE));armed.set(true);var result=get(transfer.importAndSave(fixture.bundle(),preview.snapshotSha256(),Cancellation.NONE));assertEquals(ReplayTransferService.Status.IO_FAILED,result.status(),result.message());
            UUID view;try(var entries=Files.list(imported())){view=UUID.fromString(entries.findFirst().orElseThrow().getFileName().toString());}assertTrue(get(storage.discover())>0);assertFalse(Files.exists(imported().resolve(view.toString())));
            var retired=assertThrows(java.util.concurrent.ExecutionException.class,()->get(storage.getView(view)));
            assertEquals(StorageModel.Code.NOT_FOUND,assertInstanceOf(ReplayStorageService.StorageException.class,retired.getCause()).code());
        }
    }
    @Test @Timeout(35) void exportRefusesExistingDestinationAndNotesChangedSincePreview()throws Exception {
        windows();var budget=new ByteBudget(EprjLimits.DEFAULT.managedBytes());var fixture=bundle(budget);
        try(var storage=new ReplayStorageService(managed(),budget)){
            var transfer=new ReplayTransferService(storage,imported());var checked=get(transfer.inspectImport(fixture.bundle(),Cancellation.NONE));var importedResult=get(transfer.importAndSave(fixture.bundle(),checked.snapshotSha256(),Cancellation.NONE));assertEquals(ReplayTransferService.Status.IMPORTED_SAVED,importedResult.status(),importedResult.message());var preview=get(transfer.previewExport(importedResult.viewId(),Cancellation.NONE));
            Path exists=root.resolve("existing.eprb");Files.writeString(exists,"USER OLD DESTINATION");assertEquals(ReplayTransferService.Status.IO_FAILED,get(transfer.export(importedResult.viewId(),preview.revision(),exists,Privacy.ORIGINAL,Cancellation.NONE)).status());assertEquals("USER OLD DESTINATION",Files.readString(exists));
            Path notes=imported().resolve(importedResult.viewId().toString()).resolve(TransportFixture.SOURCE+".notes.json");Files.write(notes,new byte[]{'\n'},StandardOpenOption.APPEND);Path refused=root.resolve("refused.eprb");assertEquals(ReplayTransferService.Status.STALE_SOURCE,get(transfer.export(importedResult.viewId(),preview.revision(),refused,Privacy.ORIGINAL,Cancellation.NONE)).status());assertFalse(Files.exists(refused));assertArrayEquals(fixture.notes(),Files.readAllBytes(notes.resolveSibling(TransportFixture.SOURCE+".imported-notes.json")));await(()->budget.used()==0);
        }
    }
    @Test @Timeout(35) void movedJournalFromFailedImportIsRolledBackByDiscovery()throws Exception {
        windows();var budget=new ByteBudget(EprjLimits.DEFAULT.managedBytes());var fixture=bundle(budget);var armed=new java.util.concurrent.atomic.AtomicBoolean();var once=new java.util.concurrent.atomic.AtomicBoolean(true);
        var files=new ManagedFileAccess(managed(),(operation,path)->{Path parent=path.getParent();if(armed.get()&&once.get()&&operation==ManagedFileAccess.Operation.AFTER_MOVE&&path.getFileName().toString().endsWith(".eprj")&&parent!=null&&parent.endsWith("saved")){once.set(false);throw new java.io.IOException("Stop after journal move");}});
        try(var storage=new ReplayStorageService(managed(),budget,java.time.Clock.systemUTC(),files,new StorageLeaseRegistry())){
            var transfer=new ReplayTransferService(storage,imported());var preview=get(transfer.inspectImport(fixture.bundle(),Cancellation.NONE));armed.set(true);var result=get(transfer.importAndSave(fixture.bundle(),preview.snapshotSha256(),Cancellation.NONE));assertEquals(ReplayTransferService.Status.IO_FAILED,result.status(),result.message());assertTrue(get(storage.discover())>0);
            Path saved=managed().resolve("saved");if(Files.exists(saved))try(var entries=Files.list(saved)){assertTrue(entries.noneMatch(path->path.getFileName().toString().endsWith(".eprj")));}
            try(var namespaces=Files.list(imported())){assertTrue(namespaces.findAny().isEmpty());}
        }
    }
    @Test @Timeout(30) void nativeStagingCloseFaultCannotReturnImportedSaved()throws Exception {
        windows();Path source=TransportFixture.journal(root.resolve("external"),RECORDING);var budget=new ByteBudget(EprjLimits.DEFAULT.managedBytes());var armed=new java.util.concurrent.atomic.AtomicBoolean();var once=new java.util.concurrent.atomic.AtomicBoolean(true);var files=new ManagedFileAccess(managed(),(operation,path)->{if(armed.get()&&operation==ManagedFileAccess.Operation.BEFORE_CLOSE&&path.endsWith("source.snapshot")&&once.getAndSet(false))throw new java.io.IOException("Own native staging close fault");});
        try(var storage=new ReplayStorageService(managed(),budget,java.time.Clock.systemUTC(),files,new StorageLeaseRegistry())){
            var transfer=new ReplayTransferService(storage,imported());var preview=get(transfer.inspectImport(source,Cancellation.NONE));armed.set(true);var result=get(transfer.importAndSave(source,preview.snapshotSha256(),Cancellation.NONE));assertEquals(ReplayTransferService.Status.CLOSE_UNCERTAIN,result.status(),result.message());try(var page=get(storage.listPage(null))){assertTrue(page.value().entries().isEmpty());}await(()->budget.used()==0);
        }
    }
    @Test @Timeout(35) void recoveredBundleIsSavedAsPartialAndOriginalPrefixRemainsUnchanged()throws Exception {
        windows();var budget=new ByteBudget(EprjLimits.DEFAULT.managedBytes());Path complete=TransportFixture.journal(root.resolve("external-recovered"),RECORDING);long end;try(var reader=new EprjJournalReader(complete,EprjLimits.DEFAULT)){end=reader.frames().getLast().offset();}Path prefix=root.resolve("recovered-source.eprj");Files.write(prefix,Arrays.copyOf(Files.readAllBytes(complete),(int)end));byte[] before=Files.readAllBytes(prefix);var hash=new dev.expertpvp.replay.model.EprjModel.Bytes(java.security.MessageDigest.getInstance("SHA-256").digest(before));
        var old=TransportFixture.grouping(RECORDING).manifest();var partial=new dev.expertpvp.modules.MatchManifest(old.viewId(),1,old.operation(),old.rounds(),List.of(new dev.expertpvp.modules.MatchManifest.SegmentRef(RECORDING,TransportFixture.SOURCE,RECORDING+".eprj",0,30,1,3,true,"RECOVERED")),true,"Recovered unknown outcome");Path bundle=root.resolve("recovered.eprb");new ReplayTransport(TransportLimits.DEFAULT,budget).exportBundle(new BundleSource(new Grouping(partial,Privacy.ORIGINAL),List.of(new JournalSource(prefix,JournalMode.RECOVERED_PREFIX,new PrefixIdentity(RECORDING,end,hash))),List.of()),bundle,Privacy.ORIGINAL,root.resolve("unused"),Cancellation.NONE);
        try(var storage=new ReplayStorageService(managed(),budget)){
            var transfer=new ReplayTransferService(storage,imported());var checked=get(transfer.inspectImport(bundle,Cancellation.NONE));assertTrue(checked.recovered());var result=get(transfer.importAndSave(bundle,checked.snapshotSha256(),Cancellation.NONE));assertEquals(ReplayTransferService.Status.IMPORTED_SAVED,result.status(),result.message());UUID local;
            try(var view=get(storage.getView(result.viewId()))){assertTrue(view.value().saved());assertTrue(view.value().grouping().partial());assertTrue(view.value().grouping().segments().getFirst().partial());local=view.value().recordings().getFirst();assertEquals(StorageModel.Publication.RECOVERED_PARTIAL,view.recordings().getFirst().publication());}
            var permit=get(storage.acquireRead(local));assertEquals(StorageModel.Publication.RECOVERED_PARTIAL,permit.publication());try(var reader=new EprjJournalReader(permit.path(),EprjLimits.DEFAULT,budget)){assertEquals(EprjJournalReader.Status.RECOVERABLE,reader.status());assertEquals(Files.size(permit.path()),reader.prefixScan().validEndOffset());assertThrows(EprjException.class,reader::openSession);reader.authorizeRecoveredPrefix(new EprjJournalReader.RecoveredPrefix(local,permit.expectedIdentity().size(),permit.expectedIdentity().sha256()),()->false);try(var session=reader.openRecoveredSession()){assertNotNull(session);}}
            permit.close();get(permit.closedFuture());assertArrayEquals(before,Files.readAllBytes(prefix));await(()->budget.used()==0);
        }
    }
    @Test @Timeout(35) void unresolvedImportedReferencesGetUnavailableLocalIdsAndNeverGlobalResolution()throws Exception {
        windows();var budget=new ByteBudget(EprjLimits.DEFAULT.managedBytes());Path source=TransportFixture.journal(root.resolve("external-missing"),RECORDING);UUID missing=UUID.fromString("99999999-8888-4777-8666-555555555555");var original=TransportFixture.grouping(RECORDING).manifest();var segments=new ArrayList<>(original.segments());segments.add(new dev.expertpvp.modules.MatchManifest.SegmentRef(missing,TransportFixture.SOURCE,missing+".eprj",0,30,1,3,true,"MISSING"));var grouping=new Grouping(new dev.expertpvp.modules.MatchManifest(original.viewId(),1,original.operation(),original.rounds(),segments,true,"Partial with missing source reference"),Privacy.ORIGINAL);Path bundle=root.resolve("missing.eprb");new ReplayTransport(TransportLimits.DEFAULT,budget).exportBundle(new BundleSource(grouping,List.of(new JournalSource(source,JournalMode.COMPLETE)),List.of()),bundle,Privacy.ORIGINAL,root.resolve("unused"),Cancellation.NONE);
        try(var storage=new ReplayStorageService(managed(),budget)){
            var transfer=new ReplayTransferService(storage,imported());var preview=get(transfer.inspectImport(bundle,Cancellation.NONE));assertTrue(preview.warnings().stream().anyMatch(warning->warning.startsWith("MISSING_JOURNAL_REFERENCES")));var result=get(transfer.importAndSave(bundle,preview.snapshotSha256(),Cancellation.NONE));assertEquals(ReplayTransferService.Status.IMPORTED_SAVED,result.status(),result.message());
            try(var view=get(storage.getView(result.viewId()))){assertEquals(2,view.value().recordings().size());assertFalse(view.value().recordings().contains(missing));assertFalse(view.value().recordings().contains(RECORDING));assertEquals(1,view.recordings().stream().filter(row->row.publication()==StorageModel.Publication.INVALID).count());assertTrue(view.value().grouping().partial());}
            await(()->budget.used()==0);
        }
    }
    @Test @Timeout(35) void privateUnsupportedUnknownChannelRefusesFinalDestination()throws Exception {
        windows();var budget=new ByteBudget(EprjLimits.DEFAULT.managedBytes());Path original=TransportFixture.journal(root.resolve("external-unknown"),RECORDING);Path source=TransportFixture.withUnknownOptional(original,root.resolve("unknown.eprj"));byte[] before=Files.readAllBytes(source);
        try(var storage=new ReplayStorageService(managed(),budget)){
            var transfer=new ReplayTransferService(storage,imported());var checked=get(transfer.inspectImport(source,Cancellation.NONE));var importedResult=get(transfer.importAndSave(source,checked.snapshotSha256(),Cancellation.NONE));assertEquals(ReplayTransferService.Status.IMPORTED_SAVED,importedResult.status(),importedResult.message());var preview=get(transfer.previewExport(importedResult.viewId(),Cancellation.NONE));assertFalse(preview.privacySupported());Path refused=root.resolve("unsupported-private.eprb");var result=get(transfer.export(importedResult.viewId(),preview.revision(),refused,Privacy.HIDE_NAMES_HOST_TEXT,Cancellation.NONE));assertEquals(ReplayTransferService.Status.UNSUPPORTED,result.status(),result.message());assertFalse(Files.exists(refused));assertArrayEquals(before,Files.readAllBytes(source));await(()->budget.used()==0);
        }
    }
}
