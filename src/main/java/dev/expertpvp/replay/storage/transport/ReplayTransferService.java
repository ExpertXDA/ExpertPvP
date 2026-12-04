package dev.expertpvp.replay.storage.transport;

import dev.expertpvp.modules.MatchManifest;
import dev.expertpvp.replay.model.EprjModel.Bytes;
import dev.expertpvp.replay.storage.*;
import dev.expertpvp.replay.storage.fs.*;
import dev.expertpvp.replay.storage.library.*;
import dev.expertpvp.replay.storage.library.StorageModel.CompanionFileRef;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import static dev.expertpvp.replay.storage.transport.TransportModel.*;

/** Lazy orchestration on the storage worker. No executor, network, class loading or path-based writes. */
public final class ReplayTransferService {
    public enum Status {IMPORTED_SAVED,EXPORTED,STALE_SOURCE,STALE_REVISION,CANCELLED,UNSUPPORTED,QUOTA_REACHED,IO_FAILED,CLOSE_UNCERTAIN}
    public record ImportPreview(String snapshotSha256,Format format,long bytes,int journals,int summaries,int notes,boolean recovered,boolean privateDerivative,List<String>warnings){public ImportPreview{warnings=List.copyOf(warnings);}}
    public record ExportPreview(UUID viewId,long revision,long sourceBytes,int journals,int summaries,int notes,boolean privacySupported,String privacyReason,List<String>warnings){public ExportPreview{warnings=List.copyOf(warnings);}}
    public record Result(Status status,UUID viewId,Path output,long bytes,String sha256,List<String>warnings,String message){public Result{warnings=List.copyOf(warnings);}}
    private record PreviewBinding(UUID view,long revision,Map<String,String> companions){PreviewBinding{companions=Map.copyOf(companions);}}
    record ImportSpace(long stagingBytes,long companionPublicationBytes){}
    private interface Retained {boolean retryClose()throws IOException;}
    private static final TransportLimits LIMITS=new TransportLimits(EprjLimits.DEFAULT,ManagedFileAccess.MAX_FILE_BYTES);
    private static final long SPACE_MARGIN=1024L*1024;
    private final ReplayStorageService storage;private final Path importedRoot;
    private final Set<Retained> pending=Collections.newSetFromMap(new IdentityHashMap<>());
    private volatile PreviewBinding lastPreview;
    public ReplayTransferService(ReplayStorageService storage,Path importedCombatRoot){this.storage=Objects.requireNonNull(storage);this.importedRoot=Objects.requireNonNull(importedCombatRoot).toAbsolutePath().normalize();storage.configureImportNamespace(this.importedRoot);}
    private void retryPending()throws IOException {
        for(var owner:List.copyOf(pending))if(owner.retryClose())pending.remove(owner);
        if(pending.size()>=16)throw new ManagedFsException(ManagedFileAccess.Code.CLOSE_UNCERTAIN,"Too many unresolved transfer close receipts");
    }
    @FunctionalInterface private interface Work<T>{T run(Operation operation)throws Exception;}
    private <T> CompletableFuture<T> execute(Cancellation cancel,Work<T> work){Objects.requireNonNull(cancel);return storage.executeBulk(context->{retryPending();try(var operation=new Operation(context,cancel)){return work.run(operation);}});}
    public CompletableFuture<ImportPreview> inspectImport(Path selected,Cancellation cancel){return execute(cancel,operation->{
        var snapshot=operation.snapshot(selected,null);try(var inspection=operation.transport.inspect(snapshot.path(),operation.proof)){
            int journals=0,summaries=0,notes=0;boolean recovered=false;for(var entry:inspection.entries()){if(entry.kind()==Kind.JOURNAL){journals++;recovered|=entry.journal().mode()==JournalMode.RECOVERED_PREFIX;}else if(entry.kind()==Kind.RAW_SUMMARY)summaries++;else if(entry.kind()==Kind.RAW_NOTES)notes++;}
            return new ImportPreview(hex(inspection.sha256()),inspection.format(),inspection.bytes(),journals,summaries,notes,recovered,inspection.grouping()!=null&&inspection.grouping().privacy()==Privacy.HIDE_NAMES_HOST_TEXT,inspection.warnings());
        }
    });}
    public CompletableFuture<Result> importAndSave(Path selected,String expectedSnapshotSha256,Cancellation cancel){
        if(expectedSnapshotSha256==null||!expectedSnapshotSha256.matches("[0-9a-f]{64}"))return CompletableFuture.completedFuture(failure(Status.STALE_SOURCE,"Source preview SHA-256 is required"));
        return execute(cancel,operation->{
            var snapshot=operation.snapshot(selected,expectedSnapshotSha256);var publication=new StorageImportPublication(operation.context);
            try(var inspection=operation.transport.inspect(snapshot.path(),operation.proof)){
                operation.admitImport(inspection);try(var plan=publication.begin(inspection)){
                    operation.proof.protect(()->plan.retainCloseUncertain("Transport readonly channel close unconfirmed"));var ids=plan.allocatedJournalIds().iterator();
                    try(var imported=operation.transport.stageImport(snapshot.path(),operation.outputs.directory.path(),()->{if(!ids.hasNext())throw new IllegalStateException("Import UUID allocation exhausted");return ids.next();},operation.outputs,operation.proof)){
                        operation.outputs.finishWritten();var companions=operation.publishCompanions(plan.viewId(),imported.companions());operation.proof.check();
                        publication.prepare(plan,imported,operation.outputs.identities(),companions,operation.proof);operation.proof.check();
                        operation.outputs.closeReaders();publication.commit(plan,imported,operation.outputs.identities(),operation.proof);operation.proof.check();
                        return new Result(Status.IMPORTED_SAVED,plan.viewId(),null,imported.sourceBytes(),hex(imported.sourceSha256()),inspection.warnings(),"Импорт сохранён отдельно; исходник, статистика и заметки сохранены");
                    }
                }
            }
        }).exceptionally(error->failure(status(error),message(error)));
    }
    public CompletableFuture<ExportPreview> previewExport(UUID localViewId,Cancellation cancel){return execute(cancel,operation->{
        try(var bindings=new StorageImportPublication(operation.context).exportBindings(Objects.requireNonNull(localViewId),0)){
            var source=operation.bundle(bindings);long bytes=0;for(var journal:source.journals())bytes=Math.addExact(bytes,Files.size(journal.path()));for(var companion:source.companions())bytes=Math.addExact(bytes,Files.size(companion.path()));
            String privacyReason="";boolean supported=true;for(var journal:source.journals())try{var slice=new JournalOps.Source(journal.path(),0,Files.size(journal.path()),journal.mode(),journal.expectedPrefix());PrivacyRewriter.preflight(slice,LIMITS,operation.context.budget(),operation.transport.decodeBudget(),operation.proof);}catch(EprjException unsupported){if(!unsupported.code().startsWith("PRIVACY"))throw unsupported;supported=false;privacyReason=unsupported.getMessage();break;}
            int summaries=(int)source.companions().stream().filter(item->item.kind()==Kind.RAW_SUMMARY).count(),notes=source.companions().size()-summaries;
            lastPreview=new PreviewBinding(localViewId,bindings.view().revision(),operation.companionHashes);
            return new ExportPreview(localViewId,bindings.view().revision(),bytes,source.journals().size(),summaries,notes,supported,privacyReason,List.of("Экспорт использует сохранённые сводки и заметки","UUID остаются связуемыми; приватная копия исключает raw statistics и notes"));
        }
    });}
    public CompletableFuture<Result> export(UUID localViewId,long expectedRevision,Path createNewDestination,Privacy privacy,Cancellation cancel){return execute(cancel,operation->{
        try(var bindings=new StorageImportPublication(operation.context).exportBindings(Objects.requireNonNull(localViewId),expectedRevision)){
            var source=operation.bundle(bindings);var preview=lastPreview;if(preview!=null&&preview.view().equals(localViewId)&&preview.revision()==expectedRevision&&!preview.companions().equals(operation.companionHashes))throw new EprjException("SOURCE_CHANGED","Saved notes/statistics changed after export preview");
            Path destination=Objects.requireNonNull(createNewDestination).toAbsolutePath().normalize();String leaf=ManagedFileAccess.validateLeaf(destination.getFileName().toString());var external=operation.group(destination.getParent(),false,false);if(!external.directory.absent(leaf))throw new FileAlreadyExistsException(destination.toString());
            String staged="export-"+operation.context.operationId()+".pending";var output=external.create(staged);Path working=operation.outputs.directory.path().resolve("private");NativeOutputs privateOutputs=null;
            if(privacy==Privacy.HIDE_NAMES_HOST_TEXT||source.grouping().privacy()==Privacy.HIDE_NAMES_HOST_TEXT){privateOutputs=operation.newPrivateOutputs(working);}
            var exported=operation.transport.exportBundle(source,new OutputTarget(output.path(),output.channel(),output::force),Objects.requireNonNull(privacy),working,privateOutputs==null?operation.outputs:privateOutputs,operation.proof);
            if(privateOutputs!=null)privateOutputs.finishWritten();FileIdentity identity=external.finish(output);operation.proof.check();var moved=external.directory.move(staged,external.directory,leaf,identity,null);if(!moved.confirmed())throw new ManagedFsException(moved.code(),"Export final publication unconfirmed");
            return new Result(Status.EXPORTED,localViewId,destination,exported.bytes(),hex(exported.sha256()),exported.warnings(),"Новая проверенная копия создана; исходные файлы сохранены");
        }
    }).exceptionally(error->failure(status(error),message(error)));}
    private static String hex(Bytes value){return HexFormat.of().formatHex(value.array());}
    static ImportSpace importSpace(Inspection inspection){long staging=0,companions=0;for(var entry:inspection.entries()){if(entry.kind()==Kind.GROUPING)continue;staging=Math.addExact(staging,Math.addExact(entry.bytes(),entry.kind()==Kind.JOURNAL?256:0));if(entry.kind()==Kind.RAW_SUMMARY)companions=Math.addExact(companions,entry.bytes());else if(entry.kind()==Kind.RAW_NOTES)companions=Math.addExact(companions,Math.multiplyExact(entry.bytes(),2));}return new ImportSpace(staging,companions);}
    private static Result failure(Status status,String message){return new Result(status,null,null,0,"",List.of("Неподтверждённые собственные staging-файлы сохраняются; исходник не удалён"),message);}
    private static Throwable cause(Throwable failure){while((failure instanceof CompletionException||failure instanceof ExecutionException)&&failure.getCause()!=null)failure=failure.getCause();return failure;}
    private static String message(Throwable failure){var actual=cause(failure);return actual.getMessage()==null?actual.toString():actual.getMessage();}
    private static Status status(Throwable failure){
        var actual=cause(failure);
        if(actual instanceof ManagedFsException fs)return switch(fs.code()){case CLOSE_UNCERTAIN,BUSY->Status.CLOSE_UNCERTAIN;case UNSUPPORTED,UNSAFE_PATH,REPARSE_POINT,HARD_LINK->Status.UNSUPPORTED;case SIZE_LIMIT,ADMISSION_LIMIT->Status.QUOTA_REACHED;case CANCELLED->Status.CANCELLED;default->Status.IO_FAILED;};
        if(actual instanceof ReplayStorageService.StorageException storage)return switch(storage.code()){case CLOSE_UNCERTAIN->Status.CLOSE_UNCERTAIN;case UNSUPPORTED,UNSAFE_PATH->Status.UNSUPPORTED;case QUOTA_REACHED->Status.QUOTA_REACHED;case CANCELLED->Status.CANCELLED;case STALE_REVISION->Status.STALE_REVISION;default->Status.IO_FAILED;};
        if(actual instanceof EprjException e)return switch(e.code()){case "SOURCE_CHANGED"->Status.STALE_SOURCE;case "STALE_REVISION"->Status.STALE_REVISION;case "CANCELLED"->Status.CANCELLED;case "TRANSPORT_CLOSE_UNCERTAIN"->Status.CLOSE_UNCERTAIN;case "FILE_LIMIT","TRANSPORT_LIMIT","MEMORY_LIMIT","DECODE_LIMIT","COMPRESSION_RATIO"->Status.QUOTA_REACHED;default->e.code().startsWith("PRIVACY")?Status.UNSUPPORTED:Status.IO_FAILED;};
        return actual instanceof InterruptedIOException?Status.CANCELLED:Status.IO_FAILED;
    }
    private final class Proof implements Cancellation {
        final Cancellation caller;final List<Runnable> protection=new ArrayList<>();boolean uncertain;
        Proof(Cancellation caller){this.caller=caller;}
        public boolean cancelled(){return caller.cancelled()||storage.diagnostics().closed()||Thread.currentThread().isInterrupted();}
        void protect(Runnable action){protection.add(action);if(uncertain)action.run();}
        public void readClosed(Path path,boolean confirmed,IOException failure){if(!confirmed){uncertain=true;for(var action:protection)action.run();}caller.readClosed(path,confirmed,failure);}
        public void check()throws EprjException{Cancellation.super.check();if(uncertain)throw new EprjException("TRANSPORT_CLOSE_UNCERTAIN","Readonly transport channel close was not confirmed");}
    }
    private final class Operation implements AutoCloseable {
        final ReplayStorageService.BulkContext context;final Proof proof;final ReplayTransport transport;final ByteBudget.Reservation scratch;
        final NativeOutputs outputs;final List<Group> groups=new ArrayList<>();final List<NativeOutputs> factories=new ArrayList<>();final List<Map.Entry<String,ManagedFileAccess.DirectoryIdentity>> ownedDirectories=new ArrayList<>();final Map<String,Group> byParent=new HashMap<>();final Set<String> missingParents=new HashSet<>();final Map<String,String> companionHashes=new TreeMap<>();
        Operation(ReplayStorageService.BulkContext context,Cancellation cancel)throws IOException{
            this.context=context;proof=new Proof(cancel);scratch=context.budget().reserve(131072);transport=new ReplayTransport(LIMITS,context.budget());NativeOutputs created;
            try{created=new NativeOutputs(context.operationDirectory(),false,context,proof);factories.add(created);}catch(IOException|RuntimeException failure){scratch.close();throw failure;}outputs=created;
        }
        Group group(Path parent,boolean create,boolean readonly)throws IOException{
            String key=(readonly?"R:":"W:")+parent.toAbsolutePath().normalize();Group existing=byParent.get(key);if(existing!=null)return existing;
            var result=new Group(parent,create,readonly,context,proof);groups.add(result);try{result.open();byParent.put(key,result);return result;}catch(IOException|RuntimeException failure){try{result.close();}catch(IOException cleanup){failure.addSuppressed(cleanup);}groups.remove(result);throw failure;}
        }
        ManagedFileAccess.GuardedFile optional(Path path)throws IOException{String parent=path.getParent().toAbsolutePath().normalize().toString();if(missingParents.contains(parent))return null;Group group;
            try{group=group(path.getParent(),false,true);}catch(ManagedFsException absent){if(absent.code()!=ManagedFileAccess.Code.NOT_FOUND)throw absent;missingParents.add(parent);return null;}
            if(group.directory.absent(path.getFileName().toString()))return null;return group.read(path.getFileName().toString());
        }
        ManagedFileAccess.GuardedFile snapshot(Path selected,String expected)throws IOException{
            Path source=Objects.requireNonNull(selected).toAbsolutePath().normalize();var owner=group(source.getParent(),false,true);var input=owner.read(source.getFileName().toString());var identity=input.identity(ManagedFileAccess.MAX_FILE_BYTES,proof::cancelled);
            if(expected!=null&&!expected.equals(identity.sha256()))throw new EprjException("SOURCE_CHANGED","Selected source changed after preview");
            long required=Math.addExact(identity.size(),SPACE_MARGIN);if(Files.getFileStore(outputs.directory.path()).getUsableSpace()<required)throw new EprjException("FILE_LIMIT","Insufficient space for an owned import snapshot");
            var target=outputs.create(outputs.directory.path().resolve("source.snapshot"));copy(input,target.channel(),identity.size(),proof);target.force().run();var copied=outputs.finish(target.path());if(!copied.sha256().equals(identity.sha256())||!identity.matches(input.identity(identity.size(),proof::cancelled)))throw new EprjException("SOURCE_CHANGED","Source/snapshot digest changed");return outputs.holdRead(target.path(),copied);
        }
        void admitImport(Inspection inspection)throws IOException{var required=importSpace(inspection);if(required.stagingBytes()>LIMITS.maxOperationBytes())throw new EprjException("TRANSPORT_LIMIT","Import staging exceeds admitted operation bytes");var stagingStore=Files.getFileStore(outputs.directory.path());long stagingBytes=Math.addExact(required.stagingBytes(),SPACE_MARGIN);if(required.companionPublicationBytes()==0){if(stagingStore.getUsableSpace()<stagingBytes)throw new EprjException("FILE_LIMIT","Insufficient space for staged import outputs");return;}var companionRoot=group(importedRoot,true,false);var companionStore=Files.getFileStore(companionRoot.directory.path());if(outputs.directory.identity().volumeSerial().equals(companionRoot.directory.identity().volumeSerial())){long total=Math.addExact(stagingBytes,required.companionPublicationBytes());if(stagingStore.getUsableSpace()<total)throw new EprjException("FILE_LIMIT","Insufficient space for staged import and companion publication copies");}else{if(stagingStore.getUsableSpace()<stagingBytes||companionStore.getUsableSpace()<Math.addExact(required.companionPublicationBytes(),SPACE_MARGIN))throw new EprjException("FILE_LIMIT","Insufficient space across import staging and companion publication stores");}}
        NativeOutputs newPrivateOutputs(Path path)throws IOException{var guard=context.files().pin(path,true);ManagedFileAccess.DirectoryIdentity identity;try{identity=guard.identity();}catch(IOException|RuntimeException failure){try{guard.close();}catch(IOException cleanup){failure.addSuppressed(cleanup);}throw failure;}var factory=new NativeOutputs(guard,true,context,proof);ownedDirectories.add(Map.entry(path.getFileName().toString(),identity));factories.add(factory);return factory;}
        List<CompanionFileRef> publishCompanions(UUID view,List<ImportedCompanion> companions)throws IOException{
            if(companions.isEmpty())return List.of();var namespace=group(importedRoot.resolve(view.toString()),true,false);var published=new ArrayList<CompanionFileRef>();
            for(var companion:companions){proof.check();var expected=outputs.identities().get(companion.path().toAbsolutePath().normalize());if(expected==null||expected.size()!=companion.bytes()||!expected.sha256().equals(hex(companion.sha256())))throw new EprjException("IMPORT_IDENTITY","Companion has no confirmed staged identity");
                var input=outputs.holdRead(companion.path(),expected);String base=companion.sourceMatchId().toString();String name=base+(companion.kind()==Kind.RAW_SUMMARY?".combat.json":".imported-notes.json");published.add(new CompanionFileRef(name,expected.size(),expected.sha256(),copyCompanion(namespace,input,name,expected)));
                if(companion.kind()==Kind.RAW_NOTES)published.add(new CompanionFileRef(base+".notes.json",expected.size(),expected.sha256(),copyCompanion(namespace,input,base+".notes.json",expected)));
            }return List.copyOf(published);
        }
        FileIdentity copyCompanion(Group group,ManagedFileAccess.GuardedFile input,String leaf,FileIdentity expected)throws IOException{var output=group.create(leaf);copy(input,output.channel(),expected.size(),proof);output.force();var identity=group.finish(output);if(identity.size()!=expected.size()||!identity.sha256().equals(expected.sha256()))throw new EprjException("SOURCE_CHANGED","Imported companion copy digest differs");var held=group.read(leaf);if(!identity.matches(held.identity(identity.size(),proof::cancelled)))throw new EprjException("SOURCE_CHANGED","Published companion changed before catalog publication");return identity;}
        BundleSource bundle(StorageImportPublication.ExportBindings bindings)throws IOException{
            var view=bindings.view();var journals=new ArrayList<JournalSource>();for(var recording:bindings.recordings()){
                if(recording.publication()!=StorageModel.Publication.READY&&recording.publication()!=StorageModel.Publication.RECOVERED_PARTIAL)continue;
                var permit=context.acquireRead(recording.id());proof.protect(()->permit.retainCloseUncertain("Transport reader physical close unconfirmed"));var identity=permit.expectedIdentity();var mode=permit.publication()==StorageModel.Publication.RECOVERED_PARTIAL?JournalMode.RECOVERED_PREFIX:JournalMode.COMPLETE;
                journals.add(new JournalSource(permit.path(),mode,mode==JournalMode.RECOVERED_PREFIX?new PrefixIdentity(permit.recordingId(),identity.size(),new Bytes(HexFormat.of().parseHex(identity.sha256()))):null));
            }
            if(journals.isEmpty())throw new EprjException("NOT_READY","No readable owned journal remains in this view");var companions=new ArrayList<CompanionSource>();Path summaryBase=view.importNamespace()==null?importedRoot.getParent().resolve("combat"):importedRoot.resolve(view.importNamespace().toString());Path notesBase=view.importNamespace()==null?importedRoot.getParent().resolve("combat-notes"):summaryBase;
            for(UUID source:view.sourceMatches())for(Kind kind:List.of(Kind.RAW_SUMMARY,Kind.RAW_NOTES)){
                Path path=(kind==Kind.RAW_SUMMARY?summaryBase:notesBase).resolve(source+(kind==Kind.RAW_SUMMARY?".combat.json":".notes.json"));var file=optional(path);if(file==null)continue;long cap=kind==Kind.RAW_SUMMARY?SUMMARY_LIMIT:NOTES_LIMIT;var identity=file.identity(cap,proof::cancelled);companionHashes.put(kind+"/"+source,identity.sha256());companions.add(new CompanionSource(kind,source,path));
            }
            var grouping=view.grouping();if(grouping==null)grouping=new MatchManifest(view.id(),view.revision(),"EXPORT",List.of(),List.of(),true,"Logical grouping unavailable; outcome unknown");
            return new BundleSource(new Grouping(grouping,view.reason().endsWith("_PRIVATE")?Privacy.HIDE_NAMES_HOST_TEXT:Privacy.ORIGINAL),journals,companions);
        }
        public void close()throws IOException{IOException first=null;boolean factoriesClosed=true;for(int i=factories.size()-1;i>=0;i--)try{factories.get(i).close();}catch(IOException failure){factoriesClosed=false;if(first==null)first=failure;else first.addSuppressed(failure);}if(factoriesClosed)for(int i=ownedDirectories.size()-1;i>=0;i--){var owned=ownedDirectories.get(i);try{var deleted=outputs.directory.deleteEmptyDirectory(owned.getKey(),owned.getValue(),()->false);if(!deleted.deleted())throw new ManagedFsException(deleted.code(),"Private transfer staging directory retirement unconfirmed");}catch(IOException failure){if(first==null)first=failure;else first.addSuppressed(failure);}}for(int i=groups.size()-1;i>=0;i--)try{groups.get(i).close();}catch(IOException failure){if(first==null)first=failure;else first.addSuppressed(failure);}scratch.close();if(first!=null)throw first;}
    }
    private static void copy(ManagedFileAccess.GuardedFile source,java.nio.channels.SeekableByteChannel output,long bytes,Cancellation cancel)throws IOException{source.channel().position(0);byte[] scratch=new byte[65536];long copied=0;while(copied<bytes){cancel.check();var buffer=ByteBuffer.wrap(scratch,0,(int)Math.min(scratch.length,bytes-copied));int count=0,stalls=0;while(buffer.hasRemaining()){int read=source.channel().read(buffer);if(read<0)throw new EOFException("Native source shortened");if(read==0&&++stalls>16)throw new IOException("Native source stalled");if(read>0){count+=read;stalls=0;}}buffer.flip();while(buffer.hasRemaining()){cancel.check();int written=output.write(buffer);if(written==0&&++stalls>16)throw new IOException("Native output stalled");if(written>0)stalls=0;}copied+=count;}}
    private final class Group implements AutoCloseable,Retained {
        final ManagedFileAccess files;final Path parent;final boolean create;final ByteBudget.Account charge;final List<ManagedFileAccess.GuardedFile> handles=new ArrayList<>();ManagedFileAccess.GuardedDirectory directory;boolean sticky,closed;
        Group(Path parent,boolean create,boolean readonly,ReplayStorageService.BulkContext context,Proof proof)throws IOException{this.parent=parent.toAbsolutePath().normalize();this.create=create;files=readonly?ManagedFileAccess.readOnly(this.parent):new ManagedFileAccess(this.parent);charge=context.budget().account();charge.grow(524288);proof.protect(()->sticky=true);}
        void open()throws IOException{directory=files.pin(parent,create);}
        ManagedFileAccess.GuardedFile read(String leaf)throws IOException{charge.grow(2048);var file=directory.openRead(leaf);handles.add(file);return file;}
        ManagedFileAccess.GuardedFile create(String leaf)throws IOException{charge.grow(2048);var file=directory.createNew(leaf);handles.add(file);return file;}
        FileIdentity finish(ManagedFileAccess.GuardedFile file)throws IOException{var identity=file.identity(ManagedFileAccess.MAX_FILE_BYTES,()->false);if(!file.closeReceipt().confirmed())throw new ManagedFsException(ManagedFileAccess.Code.CLOSE_UNCERTAIN,"Transfer output close unconfirmed");return identity;}
        public boolean retryClose(){if(closed)return true;if(sticky)return false;boolean confirmed=true;for(var file:handles)confirmed&=file.closeReceipt().confirmed();if(directory!=null)confirmed&=directory.closeReceipt().confirmed();if(directory==null)confirmed&=files.retryPendingCloses().confirmed();if(confirmed&&files.diagnostics().liveHandles()==0){closed=true;charge.close();pending.remove(this);return true;}return false;}
        public void close()throws IOException{if(!retryClose()){pending.add(this);throw new ManagedFsException(ManagedFileAccess.Code.CLOSE_UNCERTAIN,"External source/destination native close unconfirmed");}}
    }
    private final class NativeOutputs implements OutputFactory,AutoCloseable,Retained {
        final ManagedFileAccess.GuardedDirectory directory;final ManagedFileAccess access;final boolean ownDirectory;final ByteBudget.Account charge;final Proof proof;final Map<Path,ManagedFileAccess.GuardedFile> files=new LinkedHashMap<>();final Map<Path,FileIdentity> identities=new LinkedHashMap<>();final List<ManagedFileAccess.GuardedFile> readers=new ArrayList<>();boolean sticky,filesRetired,closed;
        NativeOutputs(ManagedFileAccess.GuardedDirectory directory,boolean ownDirectory,ReplayStorageService.BulkContext context,Proof proof)throws IOException{this.directory=directory;access=context.files();this.ownDirectory=ownDirectory;this.proof=proof;charge=context.budget().account();charge.grow(65536);proof.protect(()->sticky=true);}
        public OutputTarget create(Path path)throws IOException{proof.check();Path owned=path.toAbsolutePath().normalize();if(closed||!Objects.equals(owned.getParent(),directory.path().toAbsolutePath().normalize())||files.size()>=MAX_ENTRIES||files.containsKey(owned))throw new EprjException("TRANSPORT_OUTPUT","Output is not a fresh bounded generated leaf");charge.grow(2048);var file=directory.createNew(ManagedFileAccess.validateLeaf(owned.getFileName().toString()));files.put(owned,file);return new OutputTarget(owned,file.channel(),file::force);}
        FileIdentity finish(Path path)throws IOException{Path owned=path.toAbsolutePath().normalize();var known=identities.get(owned);if(known!=null)return known;var file=files.get(owned);if(file==null)throw new EprjException("TRANSPORT_OUTPUT","Unknown owned output");var identity=file.identity(ManagedFileAccess.MAX_FILE_BYTES,proof::cancelled);identities.put(owned,identity);if(!file.closeReceipt().confirmed())throw new ManagedFsException(ManagedFileAccess.Code.CLOSE_UNCERTAIN,"Staging output close unconfirmed");return identity;}
        void finishWritten()throws IOException{for(var path:files.keySet())finish(path);}
        Map<Path,FileIdentity> identities(){return Map.copyOf(identities);}
        ManagedFileAccess.GuardedFile holdRead(Path path,FileIdentity expected)throws IOException{charge.grow(2048);var file=directory.openRead(path.getFileName().toString());readers.add(file);if(!expected.matches(file.identity(expected.size(),proof::cancelled)))throw new EprjException("SOURCE_CHANGED","Closed staging identity changed before readonly use");return file;}
        void closeReaders()throws IOException{for(var reader:readers)if(!reader.closeReceipt().confirmed())throw new ManagedFsException(ManagedFileAccess.Code.CLOSE_UNCERTAIN,"Staging reader close unconfirmed before import commit");}
        public boolean retryClose()throws IOException{if(closed)return true;if(sticky)return false;access.retryPendingCloses();for(var entry:files.entrySet())if(!identities.containsKey(entry.getKey()))identities.put(entry.getKey(),entry.getValue().identity(ManagedFileAccess.MAX_FILE_BYTES,()->false));boolean confirmed=true;for(var file:files.values())confirmed&=file.closeReceipt().confirmed();for(var reader:readers)confirmed&=reader.closeReceipt().confirmed();if(!confirmed)return false;if(!filesRetired){for(var entry:identities.entrySet()){String leaf=entry.getKey().getFileName().toString();if(directory.absent(leaf))continue;var deleted=directory.delete(leaf,entry.getValue(),entry.getValue().size(),()->false);if(!deleted.deleted()){if(deleted.code()==ManagedFileAccess.Code.CLOSE_UNCERTAIN)return false;throw new ManagedFsException(deleted.code(),"Native transfer staging leaf retirement unconfirmed");}}filesRetired=true;}if(ownDirectory&&!directory.closeReceipt().confirmed())return false;closed=true;charge.close();pending.remove(this);return true;}
        public void close()throws IOException{try{if(!retryClose()){pending.add(this);throw new ManagedFsException(ManagedFileAccess.Code.CLOSE_UNCERTAIN,"Native transfer staging close unconfirmed");}}catch(IOException failure){pending.add(this);throw failure;}}
    }
}
