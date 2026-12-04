package dev.expertpvp.replay.storage.library;

import dev.expertpvp.modules.MatchManifest;
import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.storage.*;
import dev.expertpvp.replay.storage.fs.*;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static dev.expertpvp.replay.storage.library.StorageModel.*;

/** Lazy worker-side ownership. UI callers never perform filesystem IO or wait for physical retirement. */
public final class ReplayStorageService implements AutoCloseable {
    static final long MIN_USABLE_SPACE_BYTES=64L*1024*1024;
    public record ClosedSegment(Reason reason){public ClosedSegment{Objects.requireNonNull(reason);}}
    public record CleanupReport(int viewsVisited,int filesDeleted,int pending,Code code){}
    public record Diagnostics(boolean workerStarted,int queued,int active,int permits,int retirements,
                              long managedBytes,int nativeHandles,boolean closed){}
    public record RecordingInfo(UUID id,long revision,Publication publication,Placement placement,boolean saved,
                                boolean pinned,Operation operation,long journalBytes,String reason){}
    public static final class StorageException extends IOException {
        private final Code code;
        public StorageException(Code code,String message){super(message);this.code=code;}
        public StorageException(Code code,String message,Throwable cause){super(message,cause);this.code=code;}
        public Code code(){return code;}
    }
    public static final class ViewSnapshot implements AutoCloseable {
        private final RevisionCatalog.Snapshot<View> snapshot;
        private final List<RecordingInfo> recordings;private final ByteBudget.Reservation charge;
        private ViewSnapshot(RevisionCatalog.Snapshot<View> snapshot,List<RecordingInfo> recordings,ByteBudget.Reservation charge){this.snapshot=snapshot;this.recordings=List.copyOf(recordings);this.charge=charge;}
        public View value(){return snapshot.value();}
        public List<RecordingInfo> recordings(){snapshot.value();return recordings;}
        @Override public void close(){snapshot.close();charge.close();}
    }
    public static final class PageSnapshot implements AutoCloseable {
        private final Page<ViewSummary> page;private final ByteBudget.Reservation reservation;private boolean closed;
        private PageSnapshot(Page<ViewSummary> page,ByteBudget.Reservation reservation){this.page=page;this.reservation=reservation;}
        public synchronized Page<ViewSummary> value(){if(closed)throw new IllegalStateException("Page released");return page;}
        @Override public synchronized void close(){if(!closed){closed=true;reservation.close();}}
    }
    private final Path root;
    private final ByteBudget budget;
    private final Clock clock;
    private final ManagedFileAccess files;
    private final StorageLeaseRegistry registry;
    private final EprjJournalReader.ChannelOpener validationOpener;
    private final StorageWorker worker=new StorageWorker();
    private final RevisionCatalog catalog;
    private final Set<Permit> permits=Collections.newSetFromMap(new IdentityHashMap<>());
    private final List<RetainedGate> uncertainGates=new ArrayList<>();
    private record RetainedGate(StorageLeaseRegistry.Gate gate,Pin pin){}
    private volatile boolean closed;
    private volatile ReplayRetention.Policy maintenancePolicy;
    private Transaction currentTransaction;
    private final AtomicBoolean bulkAdmitted=new AtomicBoolean();
    private Path importedRoot;private ManagedFileAccess importedFiles;
    @FunctionalInterface public interface BulkOperation<T>{T run(BulkContext context)throws Exception;}
    @FunctionalInterface interface CatalogAction<T>{T run(RevisionCatalog catalog,StorageLeaseRegistry.Gate gate)throws Exception;}

    public ReplayStorageService(Path root,ByteBudget budget){this(root,budget,Clock.systemUTC(),new ManagedFileAccess(root),new StorageLeaseRegistry());}
    public ReplayStorageService(Path root,ByteBudget budget,Clock clock,ManagedFileAccess files,StorageLeaseRegistry registry){
        this(root,budget,clock,files,registry,path->{Set<OpenOption> options=new HashSet<>(List.of(StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS));if(System.getProperty("os.name","").startsWith("Windows"))options.add(com.sun.nio.file.ExtendedOpenOption.NOSHARE_DELETE);return java.nio.channels.FileChannel.open(path,options);});
    }
    /** Actual channel close-fault seam; all ordinary IO still goes through the same semantic reader and native ownership. */
    public ReplayStorageService(Path root,ByteBudget budget,Clock clock,ManagedFileAccess files,StorageLeaseRegistry registry,EprjJournalReader.ChannelOpener validationOpener){
        this.root=Objects.requireNonNull(root).toAbsolutePath().normalize();this.budget=Objects.requireNonNull(budget);
        this.clock=Objects.requireNonNull(clock);this.files=Objects.requireNonNull(files);this.registry=Objects.requireNonNull(registry);
        this.validationOpener=Objects.requireNonNull(validationOpener);
        if(!this.root.equals(files.root()))throw new IllegalArgumentException("Managed root mismatch");
        catalog=new RevisionCatalog(this.root,files,budget);
    }
    public Path root(){return root;}
    /** Registers the sole imported-companion root before worker activity so deletion and recovery share its ownership boundary. */
    public synchronized void configureImportNamespace(Path path){Path configured=Objects.requireNonNull(path).toAbsolutePath().normalize();if(importedRoot!=null){if(!importedRoot.equals(configured))throw new IllegalStateException("Imported companion root already configured");return;}if(worker.diagnostics().started())throw new IllegalStateException("Imported companion root must be configured before storage activity");importedRoot=configured;importedFiles=new ManagedFileAccess(configured);}
    /** Pure preference update; it does not start the worker, create directories, or scan existing files. */
    public void configureRetention(ReplayRetention.Policy policy){maintenancePolicy=Objects.requireNonNull(policy);}
    public Diagnostics diagnostics(){var state=worker.diagnostics();int nativeHandles=files.diagnostics().liveHandles()+(importedFiles==null?0:importedFiles.diagnostics().liveHandles());return new Diagnostics(state.started(),state.queued(),state.active(),state.leases(),state.retirements(),budget.used(),nativeHandles,closed);}
    /** One admitted bulk operation, serialized on the same worker as catalog ownership and UI actions. */
    public <T> CompletableFuture<T> executeBulk(BulkOperation<T> operation){Objects.requireNonNull(operation);
        if(!bulkAdmitted.compareAndSet(false,true))return CompletableFuture.failedFuture(problem(Code.BUSY,"A storage bulk operation is already admitted"));
        var result=new CompletableFuture<T>();var contextRef=new java.util.concurrent.atomic.AtomicReference<BulkContext>();
        var task=submit(()->{if(result.isCancelled())throw problem(Code.CANCELLED,"Bulk cancelled before IO");T value=null;
            try(var context=new BulkContext()){contextRef.set(context);value=operation.run(context);return value;}
            catch(Exception|Error failure){if(value instanceof AutoCloseable owned)try{owned.close();}catch(Exception|Error cleanup){if(cleanup!=failure)failure.addSuppressed(cleanup);}throw failure;}
        });
        task.whenComplete((value,failure)->{
            BulkContext context=contextRef.get();var retired=context==null?CompletableFuture.<Void>completedFuture(null):context.retired();
            retired.whenComplete((unused,retirementFailure)->{
                try{
                    Throwable error=failure==null?retirementFailure:failure;if(failure!=null&&retirementFailure!=null&&failure!=retirementFailure)failure.addSuppressed(retirementFailure);
                    if(error!=null){if(value instanceof AutoCloseable owned)try{owned.close();}catch(Exception close){error.addSuppressed(close);}bulkAdmitted.set(false);result.completeExceptionally(error);}
                    else{bulkAdmitted.set(false);if(!result.complete(value)&&value instanceof AutoCloseable owned)try{owned.close();}catch(Exception ignored){/* Owner close retains its receipt; cancelled operation cannot publish success. */}}
                }catch(Throwable callback){bulkAdmitted.set(false);result.completeExceptionally(callback);}
            });
        });return result;
    }
    /** Trusted synchronous service composition only. Never submit/join another operation from this worker. */
    public final class BulkContext implements AutoCloseable {
        private final UUID operationId=UUID.randomUUID();private final List<Permit> owners=new ArrayList<>();
        private ManagedFileAccess.GuardedDirectory operationDirectory;private ManagedFileAccess.DirectoryIdentity operationDirectoryIdentity;private boolean closing;
        private BulkContext(){}
        public UUID operationId(){return operationId;}
        public Path root(){return root;}
        public ManagedFileAccess files(){return files;}
        public ByteBudget budget(){return budget;}
        /** Borrowed pin; output factories close their files, this context alone closes the directory. */
        public ManagedFileAccess.GuardedDirectory operationDirectory()throws IOException{if(closing)throw problem(Code.CANCELLED,"Bulk context closed");if(operationDirectory==null){var created=files.pin(root.resolve("staging").resolve(operationId.toString()),true);try{operationDirectoryIdentity=created.identity();operationDirectory=created;}catch(IOException|RuntimeException failure){try{created.close();}catch(IOException cleanup){failure.addSuppressed(cleanup);}throw failure;}}return operationDirectory;}
        public ReadPermit acquireRead(UUID id)throws IOException{if(closing||owners.size()>=256)throw problem(Code.BUSY,"Bulk reader admission");ReadPermit permit=acquireReadNow(id);owners.add(permit);return permit;}
        <T>T withCatalog(CatalogAction<T> action)throws Exception{if(closing)throw problem(Code.CANCELLED,"Bulk context closed");try(var transaction=new Transaction()){return action.run(catalog,transaction.gate);}}
        StorageLeaseRegistry registry(){return registry;}
        StorageLeaseRegistry.Token tryRecord(StorageLeaseRegistry.Gate gate,UUID id,StorageLeaseRegistry.Mode mode)throws IOException{if(currentTransaction==null||currentTransaction.gate!=gate)throw new IllegalStateException("Current catalog gate required");return currentTransaction.tryRecord(id,mode);}
        Permit holdWrite(StorageLeaseRegistry.Gate gate,UUID id)throws IOException{if(closing||owners.size()>=256)throw problem(Code.BUSY,"Bulk writer admission");if(currentTransaction==null||currentTransaction.gate!=gate)throw new IllegalStateException("Current catalog gate required");var token=currentTransaction.record(id,StorageLeaseRegistry.Mode.WRITE);var owner=new ResourcePermit(id,currentTransaction,token);owners.add(owner);owner.directory=operationDirectory();return owner;}
        long nowMillis(){return now();}
        private CompletableFuture<Void> retired(){return CompletableFuture.allOf(owners.stream().map(Permit::closedFuture).toArray(CompletableFuture[]::new));}
        @Override public void close()throws IOException{closing=true;for(var owner:owners)owner.close();if(operationDirectory!=null){confirmed(operationDirectory.closeReceipt());try(var staging=files.pin(root.resolve("staging"),false)){var deleted=staging.deleteEmptyDirectory(operationId.toString(),operationDirectoryIdentity,()->false);if(!deleted.deleted())throw problem(deleted.code()==ManagedFileAccess.Code.CLOSE_UNCERTAIN?Code.CLOSE_UNCERTAIN:Code.IO_FAILED,"Bulk staging directory retirement unconfirmed: "+deleted.code());}}}
    }
    private <T> CompletableFuture<T> submit(Callable<T> action){
        var result=new CompletableFuture<T>();
        worker.submit(()->{if(result.isCancelled())throw problem(Code.CANCELLED,"Storage operation cancelled before execution");return action.call();}).whenComplete((value,failure)->{
            if(failure!=null)result.completeExceptionally(failure);
            else if(!result.complete(value)&&value instanceof AutoCloseable owned)try{owned.close();}catch(Exception ignored){/* Failed close retains its explicit ownership receipt. */}
        });return result;
    }
    private static StorageException problem(Code code,String message){return new StorageException(code,message);}
    private static void confirmed(ManagedFileAccess.CloseReceipt receipt)throws IOException{if(!receipt.confirmed())throw problem(Code.CLOSE_UNCERTAIN,"Native directory/file close unconfirmed: "+receipt.code());}
    private Path placement(Placement placement){return root.resolve(switch(placement){case TEMP->"temp";case SAVED->"saved";case STAGING->"staging";});}
    private long now(){return Math.max(0,clock.millis());}
    private EprjJournalReader validationReader(Path path,EprjJournalReader.CloseObserver observer)throws IOException{return new EprjJournalReader(path,EprjLimits.DEFAULT,budget,validationOpener,observer);}

    /** Every dependent OS token retains this exact ancestry pin, independently of the short catalog gate. */
    private final class Pin {
        final ManagedFileAccess.GuardedDirectory directory;int references=1;
        Pin(ManagedFileAccess.GuardedDirectory directory){this.directory=directory;}
        void retain(){references++;}
        void release()throws IOException{if(references==1){confirmed(directory.closeReceipt());references=0;}else if(references>1)references--;}
    }
    private final class Transaction implements AutoCloseable {
        final Pin pin;final StorageLeaseRegistry.Gate gate;
        final ByteBudget.Account metadata=budget.account();
        Transaction()throws IOException{
            if(currentTransaction!=null)throw new IllegalStateException("Nested catalog transaction");
            metadata.grow(ManagedFileAccess.SCRATCH_BYTES);
            ManagedFileAccess.GuardedDirectory pinned;
            try{pinned=files.pin(root.resolve("leases"),true);}catch(IOException|RuntimeException failure){metadata.close();throw failure;}
            pin=new Pin(pinned);StorageLeaseRegistry.Gate acquired;
            try{acquired=registry.tryGate(pin.directory.path());}catch(IOException|RuntimeException failure){
                if(failure instanceof StorageLeaseRegistry.LeaseException lease&&lease.retainedGate()!=null)uncertainGates.add(new RetainedGate(lease.retainedGate(),pin));
                else try{pin.release();}catch(IOException close){failure.addSuppressed(close);}metadata.close();throw failure;
            }
            if(acquired==null){try{pin.release();}finally{metadata.close();}throw problem(Code.BUSY,"Catalog gate busy");}gate=acquired;currentTransaction=this;
        }
        StorageLeaseRegistry.Token record(UUID id,StorageLeaseRegistry.Mode mode)throws IOException{
            var token=tryRecord(id,mode);if(token==null)throw problem(Code.BUSY,"Recording lease busy");return token;
        }
        StorageLeaseRegistry.Token tryRecord(UUID id,StorageLeaseRegistry.Mode mode)throws IOException{try{return registry.tryRecord(gate,id,mode);}catch(StorageLeaseRegistry.LeaseException failure){retainFailedToken(id,failure);throw failure;}}
        StorageLeaseRegistry.Token review(UUID id,boolean exclusive)throws IOException{try{return exclusive?registry.probeExclusiveReview(gate,id):registry.tryReview(gate,id);}catch(StorageLeaseRegistry.LeaseException failure){retainFailedToken(id,failure);throw failure;}}
        private void retainFailedToken(UUID id,StorageLeaseRegistry.LeaseException failure)throws IOException{if(failure.retainedToken()!=null)failedAdmission(id,this,failure.retainedToken(),null,null);}
        @Override public void close()throws IOException{try{gate.close();pin.release();}finally{currentTransaction=null;metadata.close();}}
    }
    private static long bytes(Recording record){long total=2048L+record.reason().length()*2L;for(var file:record.files().values())total=Math.addExact(total,1024L+file.identity().finalPath().length()*2L);return total;}
    private static long bytes(View view){long total=4096L+view.recordings().size()*128L+view.sourceMatches().size()*128L+(view.grouping()==null?0:view.grouping().rounds().size()*768L+view.grouping().segments().size()*1536L);for(var file:view.companions())total=Math.addExact(total,1024L+file.leaf().length()*2L+(file.identity()==null?0:file.identity().finalPath().length()*2L));return total;}
    private Recording recordingOrNull(UUID id)throws IOException{try(var snapshot=catalog.recording(id)){if(snapshot==null)return null;Recording value=snapshot.value();currentTransaction.metadata.grow(bytes(value));return value;}}
    private Recording recording(UUID id)throws IOException{Recording value=recordingOrNull(id);if(value==null)throw problem(Code.NOT_FOUND,"Recording not found");return value;}
    private View view(UUID id)throws IOException{try(var snapshot=catalog.view(id)){if(snapshot==null)throw problem(Code.NOT_FOUND,"View not found");View value=snapshot.value();currentTransaction.metadata.grow(bytes(value));return value;}}
    private void revision(View view,long expected)throws IOException{if(view.revision()!=expected)throw problem(Code.STALE_REVISION,"View changed; refresh required");}
    private void write(Recording before,Recording after)throws IOException{catalog.write(after,before.revision());}
    private void write(View before,View after)throws IOException{catalog.write(after,before.revision());}
    private record Admission(long bytes,long logicalMatches){}
    private Admission prospective(UUID source,long quota)throws IOException{
        try(var snapshot=catalog.view(source)){
            if(snapshot==null)return new Admission(quota,1);View old=snapshot.value();
            if(old.deleteRequested())throw problem(Code.STALE_REVISION,"Source view has pending deletion");
            if(old.saved())return new Admission(0,0);
            return new Admission(quota,hasTemporaryFiles(old)?0:1);
        }
    }
    /** The reservation includes its writer's current bytes, rather than charging them twice. */
    private static long temporaryBytes(Recording record){return record.placement()==Placement.TEMP&&!record.saved()?Math.max(record.reservedBytes(),record.fileBytes()):0;}
    private ReplayRetention.Pressure pressure()throws IOException{
        long[] count={0},bytes={0};
        catalog.viewsMetered((candidate,catalogBytes,catalogFiles)->{if(!RevisionCatalog.terminal(candidate)&&hasTemporaryFiles(candidate)){count[0]=Math.addExact(count[0],1L+Math.max(0,catalogFiles-1));bytes[0]=Math.addExact(bytes[0],catalogBytes);}});
        catalog.recordingsMetered((record,catalogBytes,catalogFiles)->{long physical=temporaryBytes(record);bytes[0]=Math.addExact(bytes[0],physical);if(record.placement()==Placement.TEMP&&!record.saved()&&!record.reason().equals("DELETED")){count[0]=Math.addExact(count[0],Math.max(0,catalogFiles-1));bytes[0]=Math.addExact(bytes[0],catalogBytes);}});
        return new ReplayRetention.Pressure(count[0],bytes[0]);
    }
    /** Published physical bytes and outstanding reservations share one source-match ceiling in every retention mode. */
    private long remainingMatchQuota(UUID source,long matchQuota)throws IOException{
        long used=0;
        try(var snapshot=catalog.view(source)){
            if(snapshot==null)return matchQuota;View owner=snapshot.value();currentTransaction.metadata.grow(bytes(owner));
            if(owner.deleteRequested())throw problem(Code.STALE_REVISION,"Source view has pending deletion");
            for(UUID recordingId:owner.recordings()){
                Recording record=recording(recordingId);long physical=record.fileBytes();
                used=Math.addExact(used,physical);used=Math.addExact(used,Math.max(0,record.reservedBytes()-physical));
            }
        }
        if(used>=matchQuota||matchQuota-used<64)throw problem(Code.QUOTA_REACHED,"Logical match recording quota reached");
        return matchQuota-used;
    }
    static long requiredUsableSpace(long segmentQuota,long outstanding){
        if(segmentQuota<0||outstanding<0)throw new IllegalArgumentException("Negative disk reservation");
        return Math.addExact(MIN_USABLE_SPACE_BYTES,Math.addExact(segmentQuota,outstanding));
    }

    public CompletableFuture<PageSnapshot> listPage(UUID after){return submit(()->{try(var transaction=new Transaction()){
        sweepTerminalCatalog(transaction);var charge=budget.reserve(65536);try{return new PageSnapshot(catalog.page(after),charge);}catch(IOException|RuntimeException failure){charge.close();throw failure;}
    }});}
    public CompletableFuture<ViewSnapshot> getView(UUID id){Objects.requireNonNull(id);return submit(()->{try(var transaction=new Transaction()){
        var snapshot=catalog.view(id);if(snapshot==null)throw problem(Code.NOT_FOUND,"View not found");if(RevisionCatalog.terminal(snapshot.value())){snapshot.close();throw problem(Code.NOT_FOUND,"View was deleted");}ByteBudget.Reservation charge=null;
        try{charge=budget.reserve(1024+snapshot.value().recordings().size()*4096L);var rows=new ArrayList<RecordingInfo>();
            for(UUID recording:snapshot.value().recordings())try(var record=catalog.recording(recording)){if(record!=null){Recording value=record.value();FileRef journal=value.files().get(Role.JOURNAL);rows.add(new RecordingInfo(value.id(),value.revision(),value.publication(),value.placement(),value.saved(),value.pinned(),value.operation(),journal==null?0:journal.bytes(),value.reason()));}}
            return new ViewSnapshot(snapshot,rows,charge);
        }catch(IOException|RuntimeException failure){snapshot.close();if(charge!=null)charge.close();throw failure;}
    }});}

    public abstract class Permit implements AutoCloseable {
        final ReplayStorageService owner=ReplayStorageService.this;
        final UUID id;final Pin pin;final StorageLeaseRegistry.Token token;final AtomicBoolean queued=new AtomicBoolean();
        final CompletableFuture<Void> released=new CompletableFuture<>();final AtomicBoolean uncertaintyQueued=new AtomicBoolean();final ByteBudget.Reservation metadata;
        volatile boolean uncertain,sourceCloseUncertain,confirmedClosed;
        Permit(UUID id,Transaction transaction,StorageLeaseRegistry.Token token,long metadataBytes)throws IOException{this.id=id;this.pin=transaction.pin;this.token=token;metadata=budget.reserve(metadataBytes);pin.retain();worker.leaseAcquired();synchronized(permits){permits.add(this);}}
        public UUID recordingId(){return id;}
        public boolean confirmedClosed(){return confirmedClosed;}
        public boolean closeUncertain(){return uncertain;}
        public CompletableFuture<Void> closedFuture(){return released;}
        abstract void closePayload()throws IOException;
        /** A reader close failure is not permission to drop the OS lease or its directory pins. */
        public void retainCloseUncertain(String detail){Objects.requireNonNull(detail);sourceCloseUncertain=true;uncertain=true;if(uncertaintyQueued.compareAndSet(false,true))worker.retire(()->{try{markUncertain(id,detail);}catch(IOException ignored){/* The live permit remains the stronger protection. */}finally{uncertaintyQueued.set(false);}});}
        @Override public final void close(){if(confirmedClosed)return;if(queued.compareAndSet(false,true))worker.retire(()->{
            try{
                if(sourceCloseUncertain)throw problem(Code.CLOSE_UNCERTAIN,"Owner has not supplied a successful source-close receipt");
                closePayload();token.close();pin.release();confirmedClosed=true;uncertain=false;metadata.close();worker.leaseReleased();synchronized(permits){permits.remove(this);}released.complete(null);
                runMaintenance();
            }catch(IOException|RuntimeException failure){uncertain=true;try{markUncertain(id,failure.toString());}catch(IOException metadata){failure.addSuppressed(metadata);}released.completeExceptionally(failure);}
            finally{queued.set(false);}
        });}
    }
    /** A bounded retirement owner exists even when public permit admission fails halfway through. */
    private final class ResourcePermit extends Permit {
        ManagedFileAccess.GuardedDirectory directory;ManagedFileAccess.GuardedFile file;
        ResourcePermit(UUID id,Transaction transaction,StorageLeaseRegistry.Token token)throws IOException{super(id,transaction,token,0);}
        @Override void closePayload()throws IOException{if(file!=null)confirmed(file.closeReceipt());if(directory!=null)confirmed(directory.closeReceipt());if(files.diagnostics().uncertainHandles()>0)confirmed(files.retryPendingCloses());}
        void readerClosed(boolean success,IOException failure){if(!success)retainCloseUncertain("Validation reader physical close failed");}
    }
    private void failedAdmission(UUID id,Transaction transaction,StorageLeaseRegistry.Token token,ManagedFileAccess.GuardedDirectory directory,ManagedFileAccess.GuardedFile file)throws IOException{
        var owner=new ResourcePermit(id,transaction,token);owner.directory=directory;owner.file=file;owner.close();
    }
    public final class WritePermit extends Permit {
        private final ManagedFileAccess.GuardedDirectory directory;private final long quota;private ManagedJournalIo journalIo;private final AtomicBoolean publicationQueued=new AtomicBoolean();
        private WritePermit(UUID id,Transaction transaction,StorageLeaseRegistry.Token token,ManagedFileAccess.GuardedDirectory directory,long quota)throws IOException{super(id,transaction,token,1024+ManagedFileAccess.SCRATCH_BYTES);this.directory=directory;this.quota=quota;}
        public Path path(){return directory.path().resolve(Role.JOURNAL.fileName(id));}
        public long quotaBytes(){return quota;}
        /** Called by the capture IO worker, after async admission has completed. */
        public synchronized EprjJournalIo createJournalIo(){if(confirmedClosed||queued.get()||uncertain)throw new IllegalStateException("Write permit closing");if(journalIo==null)journalIo=new ManagedJournalIo(directory,quota,()->closed);return journalIo;}
        @Override void closePayload()throws IOException{if(journalIo!=null)journalIo.close();confirmed(directory.closeReceipt());}
    }
    public final class ReadPermit extends Permit {
        private final Recording recording;private final ManagedFileAccess.GuardedDirectory directory;private final ManagedFileAccess.GuardedFile payload;
        private ReadPermit(Recording recording,Transaction transaction,StorageLeaseRegistry.Token token,ManagedFileAccess.GuardedDirectory directory,ManagedFileAccess.GuardedFile payload)throws IOException{super(recording.id(),transaction,token,bytes(recording)+1024);this.recording=recording;this.directory=directory;this.payload=payload;}
        public Path path(){return payload.path();}
        public FileIdentity expectedIdentity(){return recording.files().get(Role.JOURNAL).identity();}
        public Publication publication(){return recording.publication();}
        @Override void closePayload()throws IOException{confirmed(payload.closeReceipt());confirmed(directory.closeReceipt());}
    }
    public final class ReviewPermit extends Permit {
        private boolean dismissed;
        private ReviewPermit(UUID view,Transaction transaction,StorageLeaseRegistry.Token token)throws IOException{super(view,transaction,token,1024);}
        public UUID viewId(){return id;}
        /** Child screens transfer this permit. Only a genuine dismissal calls this method. */
        public void dismiss(){dismissed=true;close();}
        @Override void closePayload()throws IOException{if(dismissed)try(var transaction=new Transaction()){
            View old=view(id);write(old,old.next(true,old.saved(),old.pinned(),old.deleteRequested(),"REVIEW_DISMISSED"));
        }}
    }

    public CompletableFuture<WritePermit> beginWrite(UUID id,UUID sourceMatch,long matchQuota){Objects.requireNonNull(id);Objects.requireNonNull(sourceMatch);
        if(matchQuota<64||matchQuota>ManagedFileAccess.MAX_FILE_BYTES)return CompletableFuture.failedFuture(problem(Code.QUOTA_REACHED,"Recording quota outside admission"));
        return submit(()->{
            ReplayRetention.Policy policy=maintenancePolicy;
            if(policy!=null&&policy.mode()==dev.expertpvp.modules.ModuleSettings.Retention.KEEP_TEMP){
                Admission desired;try(var transaction=new Transaction()){
                    try(var existing=catalog.recording(id)){if(existing!=null)throw problem(Code.STALE_REVISION,"Recording UUID already owned");}
                    desired=prospective(sourceMatch,remainingMatchQuota(sourceMatch,matchQuota));
                }
                if(desired.bytes()>policy.bytes())throw problem(Code.QUOTA_REACHED,"Requested full recording reservation exceeds KEEP_TEMP byte allowance");
                if(desired.bytes()!=0||desired.logicalMatches()!=0)clean(policy,desired.bytes(),desired.logicalMatches(),sourceMatch);
            }
            try(var transaction=new Transaction()){
            try(var existing=catalog.recording(id)){if(existing!=null)throw problem(Code.STALE_REVISION,"Recording UUID already owned");}
            long segmentQuota=remainingMatchQuota(sourceMatch,matchQuota);
            if(policy!=null&&policy.mode()==dev.expertpvp.modules.ModuleSettings.Retention.KEEP_TEMP){Admission desired=prospective(sourceMatch,segmentQuota);var actual=pressure();
                if((desired.bytes()!=0||desired.logicalMatches()!=0)&&(Math.addExact(actual.temporaryPhysicalBytes(),desired.bytes())>policy.bytes()||Math.addExact(actual.temporaryLogicalMatches(),desired.logicalMatches())>policy.count()))throw problem(Code.QUOTA_REACHED,"Protected temporary recordings prevent admitting the full requested reservation");
            }
            var token=transaction.record(id,StorageLeaseRegistry.Mode.WRITE);ManagedFileAccess.GuardedDirectory directory=null;
            try{
                directory=files.pin(placement(Placement.TEMP),true);
                long[] outstanding={0};catalog.recordings(record->outstanding[0]=Math.addExact(outstanding[0],Math.max(0,record.reservedBytes()-record.fileBytes())));
                if(Files.getFileStore(directory.path()).getUsableSpace()<requiredUsableSpace(segmentQuota,outstanding[0]))throw problem(Code.QUOTA_REACHED,"Insufficient available space above the recording safety floor");
                for(Role role:Role.values())if(!directory.absent(role.fileName(id)))throw problem(Code.UNSAFE_PATH,"Unowned recording leaf already exists");
                try(var prior=catalog.view(sourceMatch)){
                    boolean saved=prior!=null&&prior.value().saved(),pinned=prior!=null&&prior.value().pinned();
                    if(prior!=null&&prior.value().deleteRequested())throw problem(Code.STALE_REVISION,"Source view has a pending explicit deletion");
                    var record=new Recording(id,id,1,now(),Placement.TEMP,Publication.WRITING,saved?Operation.SAVE_PENDING_MOVE:Operation.NONE,saved,pinned,false,segmentQuota,Map.of(),"OWNED_WRITE_INTENT");catalog.write(record,0);
                    if(prior==null)catalog.write(new View(sourceMatch,1,now(),List.of(id),List.of(sourceMatch),null,false,false,false,false,null,"OWNED_WRITE_INTENT"),0);
                    else{View old=prior.value();var bindings=new ArrayList<>(old.recordings());if(!bindings.contains(id))bindings.add(id);var sources=new ArrayList<>(old.sourceMatches());if(!sources.contains(sourceMatch))sources.add(sourceMatch);write(old,new View(old.id(),old.revision()+1,old.createdMillis(),bindings,sources,old.grouping(),old.reviewed(),old.saved(),old.pinned(),old.deleteRequested(),old.importNamespace(),old.companions(),"OWNED_WRITE_INTENT"));}
                }
                return new WritePermit(id,transaction,token,directory,segmentQuota);
            }catch(IOException|RuntimeException failure){try{failedAdmission(id,transaction,token,directory,null);}catch(IOException cleanup){failure.addSuppressed(cleanup);}throw failure;}
        }});
    }

    public CompletableFuture<Result> publishWrite(WritePermit permit,ClosedSegment closed){Objects.requireNonNull(permit);Objects.requireNonNull(closed);var result=new CompletableFuture<Result>();
        if(permit.owner!=this)return CompletableFuture.failedFuture(problem(Code.UNSAFE_PATH,"Write permit belongs to another storage owner"));
        if(permit.confirmedClosed||!permit.publicationQueued.compareAndSet(false,true))return CompletableFuture.failedFuture(problem(Code.BUSY,"Write publication already queued/closed"));
        worker.retire(()->{try{if(this.closed||result.isCancelled())throw problem(Code.CANCELLED,"Publication cancelled; owned intent preserved");result.complete(publish(permit,closed));}catch(Exception failure){result.completeExceptionally(failure);}finally{permit.publicationQueued.set(false);}});return result;
    }
    private Result publish(WritePermit permit,ClosedSegment closed)throws IOException{
        try(var transaction=new Transaction()){
            if(permit.confirmedClosed||permit.uncertain||permit.queued.get())throw problem(Code.CLOSE_UNCERTAIN,"Write owner already retiring");
            Recording old=recording(permit.id);if(old.publication()!=Publication.WRITING)throw problem(Code.STALE_REVISION,"Recording no longer WRITING");
            var owned=new EnumMap<Role,FileRef>(Role.class);
            try{
                for(Role role:new Role[]{Role.JOURNAL,Role.INDEX,Role.MANIFEST}){
                    FileIdentity identity=permit.directory.identity(role.fileName(old.id()),permit.quota,()->this.closed);
                    owned.put(role,new FileRef(role,identity.size(),identity.sha256(),identity));
                }
                long total=0;for(FileRef file:owned.values())total=Math.addExact(total,file.bytes());if(total>permit.quota)throw problem(Code.QUOTA_REACHED,"Physical recording plus companions exceed admitted quota");
                if(!permit.directory.absent(Role.PART.fileName(old.id()))||!permit.directory.absent(Role.INDEX_PART.fileName(old.id())))throw problem(Code.IO_FAILED,"Committed recording retains pending writer leaves");
                Reason actualReason;
                try(var nativeJournal=permit.directory.openRead(Role.JOURNAL.fileName(old.id()));var reader=validationReader(permit.path(),(success,failure)->{if(!success)permit.retainCloseUncertain("Writer publication reader close failed");})){
                    if(!owned.get(Role.JOURNAL).identity().matches(nativeJournal.identity(permit.quota,()->this.closed)))throw problem(Code.UNSAFE_PATH,"Journal changed before semantic validation");
                    if(reader.status()!=EprjJournalReader.Status.READY||!reader.header().recordingId().equals(old.id()))throw problem(Code.IO_FAILED,"Physical recording not verified READY");
                    Frame last=reader.readFrame(reader.frameCount()-1);if(last.type()!=FrameType.FOOTER||!(last.payload() instanceof Footer footer)||closed.reason()!=Reason.UNSPECIFIED&&footer.completionReason()!=closed.reason())throw problem(Code.IO_FAILED,"Physical completion reason differs from supplied completion");actualReason=footer.completionReason();
                }
                verifyManifest(permit.directory,old.id(),owned.get(Role.MANIFEST).identity());
                write(old,old.next(old.placement(),Publication.READY,old.saved()?Operation.SAVE_PENDING_MOVE:Operation.NONE,old.saved(),old.pinned(),old.deleteRequested(),0,owned,"READY_PHYSICAL_"+actualReason));
                return new Result(Code.OK,"Physical journal READY; logical grouping remains separate",null,0);
            }catch(IOException failure){
                write(old,old.next(old.placement(),Publication.RECOVERY_CANDIDATE,Operation.RECOVERING,old.saved(),old.pinned(),old.deleteRequested(),old.reservedBytes(),owned,"PUBLICATION_UNCONFIRMED"));throw failure;
            }
        }
    }

    private void verifyManifest(ManagedFileAccess.GuardedDirectory directory,UUID id,FileIdentity expected)throws IOException{
        try(var charge=budget.reserve(65536);var file=directory.openRead(Role.MANIFEST.fileName(id))){
            long length=file.channel().size();if(length<1||length>32768)throw problem(Code.IO_FAILED,"Publication sidecar size");
            if(!expected.matches(file.identity(32768,()->closed)))throw problem(Code.UNSAFE_PATH,"Publication sidecar identity changed");file.channel().position(0);
            ByteBuffer bytes=ByteBuffer.allocate((int)length);readFully(file.channel(),bytes);String text=new String(bytes.array(),java.nio.charset.StandardCharsets.UTF_8);
            // Validate the sidecar against the journal identity before using its index.
            var json=com.google.gson.JsonParser.parseString(text).getAsJsonObject();
            if(!json.get("recordingId").getAsString().equals(id.toString())||!json.get("status").getAsString().equals("READY")||!json.get("journal").getAsString().equals(Role.JOURNAL.fileName(id)))throw problem(Code.IO_FAILED,"Publication sidecar binding/status mismatch");
        }catch(RuntimeException malformed){throw new IOException("Publication sidecar invalid",malformed);}
    }
    public CompletableFuture<Result> saveGrouping(MatchManifest manifest){Objects.requireNonNull(manifest);return submit(()->{try(var transaction=new Transaction()){
        var ids=new ArrayList<UUID>();var sources=new LinkedHashSet<UUID>();for(var segment:manifest.segments()){
            Recording record=recording(segment.recordingId());if(record.publication()!=Publication.READY&&record.publication()!=Publication.RECOVERED_PARTIAL)throw problem(Code.IO_FAILED,"Grouping points to unpublished recording");ids.add(record.id());sources.add(segment.sourceMatchId());
        }
        for(var round:manifest.rounds())sources.add(round.sourceMatchId());
        try(var prior=catalog.view(manifest.viewId())){
            View old=prior==null?null:prior.value();long revision=old==null?1:old.revision()+1;
            // Grouping metadata may lag the next rotation; only explicit deletion can remove physical ownership.
            if(old!=null){for(UUID owned:old.recordings())if(!ids.contains(owned))ids.add(owned);sources.addAll(old.sourceMatches());}
            var updated=new View(manifest.viewId(),revision,old==null?now():old.createdMillis(),ids,List.copyOf(sources),manifest,old!=null&&old.reviewed(),old!=null&&old.saved(),old!=null&&old.pinned(),false,old==null?null:old.importNamespace(),old==null?List.of():old.companions(),"GROUPED");catalog.write(updated,revision-1);
            return new Result(Code.OK,"Grouping recorded",updated.id(),updated.revision());
        }
    }});}

    public CompletableFuture<ReadPermit> acquireRead(UUID id){Objects.requireNonNull(id);return submit(()->acquireReadNow(id));}
    private ReadPermit acquireReadNow(UUID id)throws IOException{try(var transaction=new Transaction()){
        Recording record=recording(id);if(record.publication()!=Publication.READY&&record.publication()!=Publication.RECOVERED_PARTIAL)throw problem(Code.NOT_FOUND,"Recording unavailable for replay");
        if(record.operation()==Operation.CLEANUP_PENDING||record.operation()==Operation.CLOSE_UNCERTAIN)throw problem(Code.BUSY,"Recording operation unresolved");
        var token=transaction.record(id,StorageLeaseRegistry.Mode.READ);ManagedFileAccess.GuardedDirectory directory=null;ManagedFileAccess.GuardedFile file=null;
        try{
            directory=files.pin(placement(record.placement()),false);file=directory.openRead(Role.JOURNAL.fileName(id));var expected=record.files().get(Role.JOURNAL);
            if(expected==null||!expected.identity().matches(file.identity(expected.bytes(),()->closed)))throw problem(Code.UNSAFE_PATH,"Managed journal identity changed");
            return new ReadPermit(record,transaction,token,directory,file);
        }catch(IOException|RuntimeException failure){try{failedAdmission(id,transaction,token,directory,file);}catch(IOException cleanup){failure.addSuppressed(cleanup);}throw failure;}
    }}
    public CompletableFuture<ReviewPermit> acquireReview(UUID id){Objects.requireNonNull(id);return submit(()->{try(var transaction=new Transaction()){
        View current=view(id);if(RevisionCatalog.terminal(current))throw problem(Code.NOT_FOUND,"View was deleted");var token=transaction.review(id,false);if(token==null)throw problem(Code.BUSY,"Review lease busy");try{return new ReviewPermit(id,transaction,token);}catch(IOException|RuntimeException failure){try{failedAdmission(id,transaction,token,null,null);}catch(IOException cleanup){failure.addSuppressed(cleanup);}throw failure;}
    }});}

    public CompletableFuture<Result> save(UUID id,long expected){return submit(()->{try(var transaction=new Transaction()){
        View old=view(id);revision(old,expected);
        // Protect every physical segment before protection of the grouping is acknowledged.
        for(UUID recording:old.recordings()){Recording record=recording(recording);if(record.files().isEmpty()&&record.publication()!=Publication.WRITING)throw problem(Code.NOT_FOUND,"Recording already gone");if(!record.saved())write(record,record.next(record.placement(),record.publication(),Operation.SAVE_PENDING_MOVE,true,record.pinned(),false,record.reservedBytes(),record.files(),"SAVE_PROTECTED"));}
        View updated=old.next(old.reviewed(),true,old.pinned(),false,"SAVE_PROTECTED");write(old,updated);boolean moved=true;
        for(UUID recording:updated.recordings())moved&=moveSaved(transaction,recording);
        return new Result(moved?Code.SAVED:Code.PROTECTED_PENDING_MOVE,moved?"Recording saved":"Protected; waiting for physical relocation",id,updated.revision());
    }});}
    public CompletableFuture<Result> setPinned(UUID id,long expected,boolean pinned){return submit(()->{try(var transaction=new Transaction()){
        View old=view(id);revision(old,expected);View updated=old.next(old.reviewed(),old.saved(),pinned,old.deleteRequested(),pinned?"PINNED":"UNPINNED");
        if(!pinned)write(old,updated);
        for(UUID recording:old.recordings()){
            Recording record=recording(recording);boolean[] otherPin={false};if(!pinned)catalog.views(other->{if(!other.id().equals(id)&&other.pinned()&&other.recordings().contains(recording)&&!other.reason().equals("DELETED")&&!other.reason().equals("REPLAY_REFERENCE_REMOVED"))otherPin[0]=true;});
            boolean protect=pinned||otherPin[0];if(record.pinned()!=protect)write(record,record.next(record.placement(),record.publication(),record.operation(),record.saved(),protect,record.deleteRequested(),record.reservedBytes(),record.files(),protect?"PINNED":"UNPINNED"));
        }
        if(pinned)write(old,updated);return new Result(Code.OK,pinned?"View and physical segments pinned":"View pin removed; other owners preserved",id,updated.revision());
    }});}
    private boolean moveSaved(Transaction transaction,UUID id)throws IOException{
        Recording old=recording(id);if(old.placement()==Placement.SAVED)return true;if(old.publication()==Publication.WRITING)return false;
        var token=transaction.tryRecord(id,StorageLeaseRegistry.Mode.WRITE);if(token==null)return false;
        try(token;var source=files.pin(placement(old.placement()),false);var destination=files.pin(placement(Placement.SAVED),true)){
            var moved=new EnumMap<Role,FileRef>(Role.class);moved.putAll(old.files());
            for(var entry:old.files().entrySet()){
                Role role=entry.getKey();FileRef before=entry.getValue();String leaf=role.fileName(id);
                if(source.absent(leaf)){
                    // An earlier interrupted relocation may have moved this exact file. Content and stable file ID remain required.
                    FileIdentity actual=destination.identity(leaf,before.bytes(),()->closed);
                    if(!actual.sameObject(before.identity())||actual.size()!=before.bytes()||!actual.sha256().equals(before.sha256()))return false;
                    moved.put(role,new FileRef(role,actual.size(),actual.sha256(),actual));continue;
                }
                var receipt=source.move(leaf,destination,leaf,before.identity(),null);if(!receipt.confirmed())return false;
                moved.put(role,new FileRef(role,receipt.identity().size(),receipt.identity().sha256(),receipt.identity()));
            }
            write(old,old.next(Placement.SAVED,old.publication(),Operation.NONE,true,old.pinned(),false,0,moved,"SAVED"));return true;
        }catch(ManagedFsException pending){if(pending.code()==ManagedFileAccess.Code.BUSY||pending.code()==ManagedFileAccess.Code.CLOSE_UNCERTAIN)return false;throw pending;}
    }
    /** Explicit confirmed user action. Automatic policy cleanup cannot create this private intent code. */
    private record Deletion(int filesDeleted,int pending,int shared,long revision){}
    public CompletableFuture<Result> delete(UUID id,long expected){return submit(()->{try(var transaction=new Transaction()){
        View old=view(id);revision(old,expected);
        if(old.reason().startsWith("IMPORTING")){var review=transaction.review(old.id(),true);boolean completed=review!=null;try{if(review!=null)completed=rollbackImportHeld(transaction,old,review);}finally{if(review!=null)review.close();}return new Result(completed?Code.DELETED:Code.DELETE_PENDING,completed?"Incomplete import rolled back":"Waiting for incomplete import ownership",id,view(id).revision());}
        View updated=old.next(old.reviewed(),old.saved(),old.pinned(),true,"USER_DELETE_REQUESTED");write(old,updated);Deletion deletion=deleteView(transaction,updated,true);
        return new Result(deletion.pending()>0?Code.DELETE_PENDING:deletion.shared()>0?Code.OK:Code.DELETED,deletion.pending()>0?"Waiting for leases or unresolved files":deletion.shared()>0?"View reference removed; shared recording files retained":"Owned replay files deleted",id,deletion.revision());
    }});}
    public CompletableFuture<Result> requestDelete(UUID id,long expected){return delete(id,expected);}

    public CompletableFuture<CleanupReport> cleanup(ReplayRetention.Policy policy){Objects.requireNonNull(policy);return submit(()->{maintenancePolicy=policy;retryPhysicalRetirements();if(files.diagnostics().uncertainHandles()>0)files.retryPendingCloses();return clean(policy);});}
    private void retryPhysicalRetirements(){List<Permit> pending;synchronized(permits){pending=List.copyOf(permits);}for(var permit:pending)if(permit.uncertain&&!permit.sourceCloseUncertain)permit.close();}
    private CleanupReport clean(ReplayRetention.Policy policy)throws IOException{return clean(policy,0,0,null);}
    private CleanupReport clean(ReplayRetention.Policy policy,long additionalBytes,long additionalMatches,UUID admissionSource)throws IOException{
        try(var transaction=new Transaction()){
            sweepTerminalCatalog(transaction);
            var current=pressure();long[] pressure={Math.addExact(current.temporaryLogicalMatches(),additionalMatches),Math.addExact(current.temporaryPhysicalBytes(),additionalBytes)};
            int[] counts={0,0,0};var attempted=new HashSet<UUID>();
            // Bounded selected batch; catalog scans do not retain all match histories.
            for(int pass=0;pass<64;pass++){
                UUID[] selected={null};long[] selectedCreated={Long.MAX_VALUE};var actual=new ReplayRetention.Pressure(pressure[0],pressure[1]);
                catalog.views(candidate->{if(candidate.reason().equals("DELETED")||candidate.reason().equals("REPLAY_REFERENCE_REMOVED"))return;
                    if(candidate.id().equals(admissionSource))return; // A continuation cannot evict its own earlier segments before its WRITE intent exists.
                    if(attempted.contains(candidate.id()))return;
                    if((userDeleteIntent(candidate)||ReplayRetention.eligible(candidate,policy,actual,now(),false))&&(selected[0]==null||candidate.createdMillis()<selectedCreated[0]||candidate.createdMillis()==selectedCreated[0]&&candidate.id().toString().compareTo(selected[0].toString())<0)){selected[0]=candidate.id();selectedCreated[0]=candidate.createdMillis();}
                });
                if(selected[0]==null)break;View candidate=view(selected[0]);attempted.add(candidate.id());counts[0]++;
                var review=transaction.review(candidate.id(),true);
                if(review==null){counts[2]++;continue;}
                try(review){
                    // A live review/match usage owns its logical intent too, not only its currently open bytes.
                    boolean user=userDeleteIntent(candidate);
                    if(!candidate.deleteRequested()){View updated=candidate.next(candidate.reviewed(),candidate.saved(),candidate.pinned(),true,"POLICY_CLEANUP");write(candidate,updated);candidate=updated;}
                    Deletion removed=deleteViewHeld(transaction,candidate,user,review);counts[1]+=removed.filesDeleted();counts[2]+=removed.pending();
                }
                var refreshed=pressure();pressure[0]=Math.addExact(refreshed.temporaryLogicalMatches(),additionalMatches);pressure[1]=Math.addExact(refreshed.temporaryPhysicalBytes(),additionalBytes);
            }
            return new CleanupReport(counts[0],counts[1],counts[2],counts[2]>0?Code.DELETE_PENDING:Code.OK);
        }
    }
    private boolean hasTemporaryFiles(View view)throws IOException{if(view.saved()||view.reason().equals("DELETED")||view.reason().equals("REPLAY_REFERENCE_REMOVED"))return false;for(UUID id:view.recordings())try(var snapshot=catalog.recording(id)){if(snapshot==null)throw problem(Code.NOT_FOUND,"Referenced recording missing");Recording record=snapshot.value();if(record.placement()==Placement.TEMP&&!record.saved()&&(!record.files().isEmpty()||record.reservedBytes()>0))return true;}return false;}
    private static boolean userDeleteIntent(View view){return view.deleteRequested()&&view.reason().equals("USER_DELETE_REQUESTED");}
    private static boolean terminal(Recording recording){return recording.deleteRequested()&&recording.publication()==Publication.INVALID&&recording.files().isEmpty()&&recording.reason().equals("DELETED");}
    private Deletion deleteView(Transaction transaction,View candidate,boolean user)throws IOException{
        if(user&&!candidate.reason().equals("USER_DELETE_REQUESTED"))throw problem(Code.UNSAFE_PATH,"Explicit deletion lacks its persisted user intent");
        var review=transaction.review(candidate.id(),true);if(review==null)return new Deletion(0,1,0,candidate.revision());
        try(review){return deleteViewHeld(transaction,candidate,user,review);}
    }
    private Deletion deleteViewHeld(Transaction transaction,View candidate,boolean user,StorageLeaseRegistry.Token review)throws IOException{
        if(!review.review()||review.mode()!=StorageLeaseRegistry.Mode.WRITE||!review.id().equals(candidate.id())||review.confirmedClosed()||review.closeUncertain())throw problem(Code.CLOSE_UNCERTAIN,"Exclusive logical view ownership required through cleanup commit");
        if(user&&!userDeleteIntent(candidate))throw problem(Code.UNSAFE_PATH,"Explicit deletion lacks its persisted user intent");
        int deleted=0,pending=0,shared=0;int[] companionCleanup=deleteImportedNamespace(candidate,false);deleted+=companionCleanup[0];pending+=companionCleanup[1];
        for(UUID id:candidate.recordings()){
            Recording old=recordingOrNull(id);if(old==null){pending++;continue;}boolean[] another={false};catalog.views(other->{if(!other.id().equals(candidate.id())&&other.recordings().contains(id)&&!RevisionCatalog.terminal(other))another[0]=true;});
            if(another[0]){shared++;continue;}
            if(terminal(old))continue;
            if((!user&&(old.saved()||old.pinned()||old.placement()!=Placement.TEMP||old.publication()==Publication.RECOVERED_PARTIAL||old.publication()==Publication.RECOVERY_CANDIDATE))||old.publication()==Publication.WRITING||old.operation()==Operation.CLOSE_UNCERTAIN){pending++;continue;}
            var token=transaction.tryRecord(id,StorageLeaseRegistry.Mode.WRITE);if(token==null){pending++;continue;}
            try(token;var directory=files.pin(placement(old.placement()),false)){
                Recording marked=old.next(old.placement(),old.publication(),Operation.CLEANUP_PENDING,old.saved(),old.pinned(),true,0,old.files(),"CLEANUP_PENDING");write(old,marked);
                var remaining=new EnumMap<Role,FileRef>(Role.class);remaining.putAll(marked.files());
                for(var entry:marked.files().entrySet()){
                    Role role=entry.getKey();if((role==Role.PART||role==Role.INDEX_PART)&&(!user||old.publication()!=Publication.RECOVERY_CANDIDATE)){pending++;continue;}
                    String leaf=role.fileName(id);
                    if(directory.absent(leaf)){remaining.remove(role);continue;}
                    try{var receipt=directory.delete(leaf,entry.getValue().identity(),entry.getValue().bytes(),()->closed);if(receipt.deleted()){remaining.remove(role);deleted++;}else pending++;}
                    catch(IOException failure){pending++;}
                }
                write(marked,marked.next(marked.placement(),remaining.isEmpty()?Publication.INVALID:marked.publication(),remaining.isEmpty()?Operation.NONE:Operation.CLEANUP_PENDING,marked.saved(),marked.pinned(),true,0,remaining,remaining.isEmpty()?"DELETED":"CLEANUP_PENDING"));
            }
        }
        View current=view(candidate.id());long revision=current.revision();if(pending==0){View terminal=current.retired(shared>0?"REPLAY_REFERENCE_REMOVED":"DELETED");write(current,terminal);revision=terminal.revision();pending+=retireTerminalCatalog(terminal);}
        return new Deletion(deleted,pending,shared,revision);
    }
    private int retireTerminalCatalog(View terminal){
        int pending=0;
        for(UUID id:terminal.recordings())try(var snapshot=catalog.recording(id)){if(snapshot!=null&&ReplayStorageService.terminal(snapshot.value())&&!catalog.retire(snapshot.value()))pending++;}catch(IOException failure){pending++;}
        if(pending==0)try{if(!catalog.retire(terminal))pending++;}catch(IOException failure){pending++;}
        return pending;
    }
    private void sweepTerminalCatalog(Transaction transaction)throws IOException{
        catalog.views(candidate->{if(!RevisionCatalog.terminal(candidate))return;var review=transaction.review(candidate.id(),true);if(review!=null)try(review){retireTerminalCatalog(candidate);}});
        // A crash may finish a terminal recording retirement after its view directory disappeared.
        // Do not retire terminal recordings still named by a nonterminal deletion intent.
        catalog.recordings(record->{if(!terminal(record))return;boolean[] referenced={false};catalog.views(view->{if(!RevisionCatalog.terminal(view)&&view.recordings().contains(record.id()))referenced[0]=true;});if(!referenced[0])try{catalog.retire(record);}catch(IOException pending){/* A later sweep retries the durable tombstone. */}});
    }
    private int[] deleteImportedNamespace(View view,boolean rollback){
        if(view.importNamespace()==null)return new int[]{0,0};if(importedFiles==null||importedRoot==null||!view.importNamespace().equals(view.id()))return new int[]{0,1};
        int deleted=0,pending=0;var refs=new HashMap<String,CompanionFileRef>();for(var ref:view.companions())refs.put(ref.leaf(),ref);var leaves=new LinkedHashSet<String>(refs.keySet());
        if(leaves.isEmpty())for(UUID source:view.sourceMatches()){leaves.add(source+".combat.json");leaves.add(source+".imported-notes.json");leaves.add(source+".notes.json");}
        try{importedFiles.retryPendingCloses();ManagedFileAccess.GuardedDirectory directory;
            try{directory=importedFiles.pin(importedRoot.resolve(view.importNamespace().toString()),false);}catch(ManagedFsException missing){if(missing.code()==ManagedFileAccess.Code.NOT_FOUND)return new int[]{0,0};throw missing;}
            try(directory){for(String leaf:leaves){if(directory.absent(leaf))continue;try{FileIdentity actual=directory.identity(leaf,ManagedFileAccess.MAX_FILE_BYTES,()->closed);CompanionFileRef expected=refs.get(leaf);
                        if(rollback&&expected!=null&&(expected.identity()!=null&&!expected.matchesOwnedObject(actual)||expected.identity()==null&&actual.size()>expected.bytes())){pending++;continue;}
                        var receipt=directory.delete(leaf,actual,actual.size(),()->closed);if(receipt.deleted())deleted++;else pending++;
                    }catch(IOException failure){pending++;}}}
            if(pending==0)try(var parent=importedFiles.pin(importedRoot,false)){var receipt=parent.deleteEmptyDirectory(view.importNamespace().toString(),()->closed);if(!receipt.deleted())pending++;}
        }catch(IOException failure){pending++;}
        return new int[]{deleted,pending};
    }
    private void runMaintenance(){if(closed)return;try{try(var transaction=new Transaction()){
        sweepTerminalCatalog(transaction);
        catalog.recordings(record->{if(record.saved()&&record.operation()==Operation.SAVE_PENDING_MOVE)moveSaved(transaction,record.id());});
        catalog.views(candidate->{if(candidate.reason().equals("USER_DELETE_REQUESTED"))deleteView(transaction,candidate,true);});
    }if(maintenancePolicy!=null)clean(maintenancePolicy);}catch(IOException ignored){/* Durable pending state and leases survive; explicit retry remains available. */}}
    private void markUncertain(UUID id,String detail)throws IOException{try(var transaction=new Transaction();var snapshot=catalog.recording(id)){if(snapshot==null)return;Recording old=snapshot.value();write(old,old.next(old.placement(),old.publication(),Operation.CLOSE_UNCERTAIN,old.saved(),old.pinned(),old.deleteRequested(),old.reservedBytes(),old.files(),"CLOSE_UNCERTAIN"));}}

    private int rollbackImports(Transaction transaction)throws IOException{
        var imports=new ArrayList<UUID>();catalog.views(view->{if(view.reason().startsWith("IMPORTING"))imports.add(view.id());});int count=0;
        for(UUID id:imports){View candidate=view(id);var review=transaction.review(id,true);if(review==null)continue;try(review){if(rollbackImportHeld(transaction,candidate,review))count++;}}
        return count;
    }
    private boolean rollbackImportHeld(Transaction transaction,View candidate,StorageLeaseRegistry.Token review)throws IOException{
        if(!review.review()||review.mode()!=StorageLeaseRegistry.Mode.WRITE||!review.id().equals(candidate.id())||review.confirmedClosed()||review.closeUncertain())throw problem(Code.CLOSE_UNCERTAIN,"Exclusive import view ownership required through rollback");
        UUID operation=importOperation(candidate.reason());var records=new ArrayList<Recording>();var tokens=new ArrayList<StorageLeaseRegistry.Token>();int pending=0;
        try{
            for(UUID id:candidate.recordings()){Recording record=recording(id);UUID recorded=importOperation(record.reason());if(recorded!=null){if(operation!=null&&!operation.equals(recorded))return false;operation=recorded;}var token=transaction.tryRecord(id,StorageLeaseRegistry.Mode.WRITE);if(token==null){pending++;continue;}tokens.add(token);records.add(record);}
            if(records.size()!=candidate.recordings().size())return false;
            for(Recording record:records)pending+=deleteImportedSavedFiles(record);
            if(operation==null)pending++;else pending+=deleteImportStaging(candidate,records,operation);
            int[] companions=deleteImportedNamespace(candidate,true);pending+=companions[1];
            if(pending!=0)return false;
            for(Recording record:records){Recording current=recording(record.id());if(!current.files().isEmpty()){
                    boolean absent=true;try(var saved=files.pin(placement(Placement.SAVED),false)){for(Role role:current.files().keySet())absent&=saved.absent(role.fileName(current.id()));}catch(ManagedFsException missing){if(missing.code()!=ManagedFileAccess.Code.NOT_FOUND)throw missing;}if(!absent)return false;
                }write(current,current.next(Placement.SAVED,Publication.INVALID,Operation.NONE,true,false,true,0,Map.of(),"DELETED"));}
            View current=view(candidate.id());write(current,current.retired("DELETED"));return true;
        }finally{for(int i=tokens.size()-1;i>=0;i--)tokens.get(i).close();}
    }
    private int deleteImportedSavedFiles(Recording record){
        if(record.files().isEmpty())return 0;int pending=0;try{ManagedFileAccess.GuardedDirectory saved;
            try{saved=files.pin(placement(Placement.SAVED),false);}catch(ManagedFsException missing){if(missing.code()==ManagedFileAccess.Code.NOT_FOUND)return 0;throw missing;}
            try(saved){for(var entry:record.files().entrySet()){String leaf=entry.getKey().fileName(record.id());if(saved.absent(leaf))continue;try{FileIdentity actual=saved.identity(leaf,entry.getValue().bytes(),()->closed);FileRef expected=entry.getValue();if(!expected.identity().sameObject(actual)||actual.size()!=expected.bytes()||!actual.sha256().equals(expected.sha256())){pending++;continue;}if(!saved.delete(leaf,actual,actual.size(),()->closed).deleted())pending++;}catch(IOException failure){pending++;}}}
        }catch(IOException failure){pending++;}return pending;
    }
    private int deleteImportStaging(View view,List<Recording> records,UUID operation){
        var leaves=new LinkedHashSet<String>();leaves.add("source.snapshot");var expected=new HashMap<String,FileRef>();
        for(Recording record:records)for(Role role:List.of(Role.JOURNAL,Role.MANIFEST)){String leaf=role.fileName(record.id());leaves.add(leaf);FileRef ref=record.files().get(role);if(ref!=null)expected.put(leaf,ref);}
        for(UUID source:view.sourceMatches()){leaves.add(source+".combat.json");leaves.add(source+".notes.json");}
        int pending=0;Path directoryPath=root.resolve("staging").resolve(operation.toString());try{ManagedFileAccess.GuardedDirectory directory;
            try{directory=files.pin(directoryPath,false);}catch(ManagedFsException missing){if(missing.code()==ManagedFileAccess.Code.NOT_FOUND)return 0;throw missing;}
            try(directory){for(String leaf:leaves){if(directory.absent(leaf))continue;try{FileIdentity actual=directory.identity(leaf,ManagedFileAccess.MAX_FILE_BYTES,()->closed);FileRef ref=expected.get(leaf);if(ref!=null&&(!ref.identity().sameObject(actual)||ref.bytes()!=actual.size()||!ref.sha256().equals(actual.sha256()))){pending++;continue;}if(!directory.delete(leaf,actual,actual.size(),()->closed).deleted())pending++;}catch(IOException failure){pending++;}}}
            if(pending==0)try(var parent=files.pin(root.resolve("staging"),false)){if(!parent.deleteEmptyDirectory(operation.toString(),()->closed).deleted())pending++;}
        }catch(IOException failure){pending++;}return pending;
    }
    private static UUID importOperation(String reason){
        if(reason==null||!reason.startsWith("IMPORTING_")||reason.length()<46)return null;String suffix=reason.substring(46);if(!suffix.isEmpty()&&!suffix.equals("_PRIVATE"))return null;try{UUID id=UUID.fromString(reason.substring(10,46));return id.toString().equals(reason.substring(10,46))?id:null;}catch(IllegalArgumentException invalid){return null;}
    }

    /** Discovery considers persisted owned intents only; unknown files/private directories are not ours. */
    public CompletableFuture<Integer> discover(){return submit(()->{try(var transaction=new Transaction()){
        int rolledBack=rollbackImports(transaction);int[] candidates={0};catalog.recordings(record->{if(record.publication()!=Publication.WRITING&&record.publication()!=Publication.RECOVERY_CANDIDATE&&record.operation()!=Operation.CLOSE_UNCERTAIN)return;
            var token=transaction.tryRecord(record.id(),StorageLeaseRegistry.Mode.WRITE);if(token==null)return;
            try(token;var directory=files.pin(placement(record.placement()),false)){
                var owned=new EnumMap<Role,FileRef>(Role.class);
                for(Role role:Role.values())if(!directory.absent(role.fileName(record.id()))){FileIdentity identity=directory.identity(role.fileName(record.id()),ManagedFileAccess.MAX_FILE_BYTES,()->closed);owned.put(role,new FileRef(role,identity.size(),identity.sha256(),identity));}
                if(record.publication()==Publication.RECOVERY_CANDIDATE&&record.operation()!=Operation.CLOSE_UNCERTAIN&&record.reservedBytes()==0&&record.files().equals(owned))return;
                write(record,record.next(record.placement(),Publication.RECOVERY_CANDIDATE,Operation.RECOVERING,record.saved(),record.pinned(),record.deleteRequested(),0,owned,"RECOVERY_CANDIDATE"));if(record.publication()!=Publication.RECOVERY_CANDIDATE)candidates[0]++;
            }
        });return rolledBack+candidates[0]+adoptClosedLegacy(transaction,64);
    }});}

    private record PhysicalManifest(UUID id,long bytes,long frames,long events,Reason reason){}
    private PhysicalManifest legacyManifest(ManagedFileAccess.GuardedFile file)throws IOException{
        final Set<String> strings=Set.of("recordingId","status","journal","index","completionReason","commitMethod");
        final Set<String> numbers=Set.of("schemaVersion","bytes","frames","events");
        var values=new HashMap<String,Object>();long length=file.channel().size();if(length<1||length>32768)throw problem(Code.UNSAFE_PATH,"Legacy manifest size");
        try(var charge=budget.reserve(65536)){
            ByteBuffer raw=ByteBuffer.allocate((int)length);readFully(file.channel(),raw);for(byte value:raw.array())if((value&255)>126||value>=0&&value<32&&value!=9&&value!=10&&value!=13)throw problem(Code.UNSAFE_PATH,"Legacy physical manifest must be closed ASCII metadata");
            try(var json=new com.google.gson.stream.JsonReader(new StringReader(new String(raw.array(),java.nio.charset.StandardCharsets.US_ASCII)))){
                json.setStrictness(com.google.gson.Strictness.STRICT);json.beginObject();
                while(json.hasNext()){
                    String name=json.nextName();if(values.containsKey(name))throw problem(Code.UNSAFE_PATH,"Duplicate legacy physical field");
                    if(strings.contains(name)){if(json.peek()!=com.google.gson.stream.JsonToken.STRING)throw problem(Code.UNSAFE_PATH,"Legacy physical text type");values.put(name,json.nextString());}
                    else if(numbers.contains(name)){if(json.peek()!=com.google.gson.stream.JsonToken.NUMBER)throw problem(Code.UNSAFE_PATH,"Legacy physical counter type");String number=json.nextString();if(!number.matches("0|[1-9][0-9]{0,18}"))throw problem(Code.UNSAFE_PATH,"Legacy physical counter range");values.put(name,Long.parseLong(number));}
                    else if(name.equals("directoryFsyncGuaranteed")){if(json.peek()!=com.google.gson.stream.JsonToken.BOOLEAN)throw problem(Code.UNSAFE_PATH,"Legacy physical boolean type");values.put(name,json.nextBoolean());}
                    else throw problem(Code.UNSAFE_PATH,"Unknown legacy physical field");
                }
                json.endObject();if(json.peek()!=com.google.gson.stream.JsonToken.END_DOCUMENT||values.size()!=11)throw problem(Code.UNSAFE_PATH,"Incomplete legacy physical schema");
            }
            UUID id=UUID.fromString((String)values.get("recordingId"));
            if(!id.toString().equals(values.get("recordingId"))||!Long.valueOf(1).equals(values.get("schemaVersion"))||!"READY".equals(values.get("status"))||!Role.JOURNAL.fileName(id).equals(values.get("journal"))||!Role.INDEX.fileName(id).equals(values.get("index"))||!"NON_REPLACING_SAME_FILESYSTEM_MOVE_AND_MANIFEST".equals(values.get("commitMethod"))||!Boolean.FALSE.equals(values.get("directoryFsyncGuaranteed")))throw problem(Code.UNSAFE_PATH,"Legacy physical binding/status mismatch");
            currentTransaction.metadata.grow(2048);return new PhysicalManifest(id,(Long)values.get("bytes"),(Long)values.get("frames"),(Long)values.get("events"),Reason.valueOf((String)values.get("completionReason")));
        }catch(IllegalArgumentException|IllegalStateException malformed){throw new IOException("Invalid closed legacy manifest",malformed);}
    }
    private int adoptClosedLegacy(Transaction transaction,int limit)throws IOException{
        int count=0,attempted=0;
        for(Placement placement:new Placement[]{Placement.SAVED,Placement.TEMP}){
            ManagedFileAccess.GuardedDirectory listing;
            try{listing=files.pin(placement(placement),false);}catch(ManagedFsException missing){if(missing.code()==ManagedFileAccess.Code.NOT_FOUND)continue;throw missing;}
            try(listing;var entries=Files.newDirectoryStream(listing.path())){for(Path path:entries){
                if(count>=limit)return count;if(closed)throw problem(Code.CANCELLED,"Legacy discovery cancelled");
                String leaf=path.getFileName().toString();if(!leaf.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.json"))continue;
                UUID id=UUID.fromString(leaf.substring(0,36));try(var prior=catalog.recording(id)){if(prior!=null)continue;}if(++attempted>limit)return count;
                var token=transaction.tryRecord(id,StorageLeaseRegistry.Mode.WRITE);if(token==null)continue;
                var owner=new ResourcePermit(id,transaction,token);
                try{
                    owner.directory=files.pin(placement(placement),false);var directory=owner.directory;
                    if(!directory.absent(Role.PART.fileName(id))||!directory.absent(Role.INDEX_PART.fileName(id)))continue;
                    PhysicalManifest meta;FileIdentity manifestIdentity;
                    try(var manifest=directory.openRead(leaf)){meta=legacyManifest(manifest);if(!meta.id().equals(id))throw problem(Code.UNSAFE_PATH,"Legacy manifest filename mismatch");manifestIdentity=manifest.identity(32768,()->closed);}
                    owner.file=directory.openRead(Role.JOURNAL.fileName(id));FileIdentity journalIdentity=owner.file.identity(ManagedFileAccess.MAX_FILE_BYTES,()->closed);
                    var sources=new LinkedHashSet<UUID>();var rounds=new LinkedHashMap<MatchManifest.RoundKey,MatchManifest.RoundRef>();
                    long[] range={Long.MAX_VALUE,0,Long.MAX_VALUE,0};boolean[] partial={false},ended={false};
                    Recording adopted;View adoptedView;
                    try(var reader=validationReader(owner.file.path(),owner::readerClosed)){
                        if(reader.status()!=EprjJournalReader.Status.READY||reader.header().protocolId()!=774||!reader.header().recordingId().equals(id)||meta.bytes()!=journalIdentity.size()||meta.frames()!=reader.frameCount()||meta.events()!=reader.eventCount())throw problem(Code.UNSAFE_PATH,"Legacy journal/manifest counters or protocol mismatch");
                        for(int ordinal=0;ordinal<reader.frameCount();ordinal++)try(var frame=reader.leaseFrame(ordinal)){
                            if(frame.frame().payload() instanceof Meta metaPayload&&!"1.21.11".equals(com.google.gson.JsonParser.parseString(metaPayload.json()).getAsJsonObject().get("gameVersion").getAsString()))throw problem(Code.UNSUPPORTED,"Legacy Minecraft version unsupported");
                            if(frame.frame().payload() instanceof Footer footer&&footer.completionReason()!=meta.reason())throw problem(Code.UNSAFE_PATH,"Legacy completion reason mismatch");
                            if(!(frame.frame().payload() instanceof EventBatch batch))continue;
                            for(TimedEvent event:batch.events()){
                                range[0]=Math.min(range[0],event.stamp().timeUs());range[1]=Math.max(range[1],event.stamp().timeUs());range[2]=Math.min(range[2],event.stamp().eventSeq());range[3]=Math.max(range[3],event.stamp().eventSeq());
                                if(event.event() instanceof GapEvent)partial[0]=true;
                                if(!(event.event() instanceof MatchRoundEvent boundary))continue;sources.add(boundary.matchId());if(sources.size()>256)throw problem(Code.UNSAFE_PATH,"Legacy source cap");
                                if(boundary.signal()==MatchSignal.MATCH_END||boundary.signal()==MatchSignal.MANUAL_END)ended[0]=true;
                                if(boundary.signal()==MatchSignal.CONFLICT||boundary.signal()==MatchSignal.DISCONNECT||boundary.signal()==MatchSignal.UNKNOWN)partial[0]=true;
                                if(boundary.roundId()==null||boundary.profileId().length()>128)continue;
                                var key=new MatchManifest.RoundKey(boundary.matchId(),boundary.roundId());
                                if(boundary.signal()==MatchSignal.ROUND_START&&!rounds.containsKey(key)){if(rounds.size()>=8192)throw problem(Code.UNSAFE_PATH,"Legacy round cap");currentTransaction.metadata.grow(768);rounds.put(key,new MatchManifest.RoundRef(boundary.matchId(),boundary.roundId(),event.stamp().timeUs(),null,"UNKNOWN",boundary.profileId(),boundary.profileVersion()));}
                                else if(boundary.signal()==MatchSignal.ROUND_END&&rounds.containsKey(key)){var start=rounds.get(key);rounds.put(key,new MatchManifest.RoundRef(start.sourceMatchId(),start.roundId(),start.startUs(),event.stamp().timeUs(),boundary.outcome().name(),start.profileId(),start.profileVersion()));}
                            }
                        }
                        var owned=new EnumMap<Role,FileRef>(Role.class);owned.put(Role.JOURNAL,new FileRef(Role.JOURNAL,journalIdentity.size(),journalIdentity.sha256(),journalIdentity));owned.put(Role.MANIFEST,new FileRef(Role.MANIFEST,manifestIdentity.size(),manifestIdentity.sha256(),manifestIdentity));
                        if(!directory.absent(Role.INDEX.fileName(id))){FileIdentity index=directory.identity(Role.INDEX.fileName(id),ManagedFileAccess.MAX_FILE_BYTES,()->closed);owned.put(Role.INDEX,new FileRef(Role.INDEX,index.size(),index.sha256(),index));}
                        var record=new Recording(id,id,1,Math.max(0,reader.header().createdMillis()),placement,Publication.READY,Operation.NONE,placement==Placement.SAVED,false,false,0,owned,"LEGACY_CLOSED_P1_ADOPTED");
                        UUID viewId=sources.size()==1?sources.iterator().next():UUID.randomUUID();MatchManifest grouping=null;
                        if(sources.size()==1&&range[2]!=Long.MAX_VALUE)grouping=new MatchManifest(viewId,1,"RECORDED",List.copyOf(rounds.values()),List.of(new MatchManifest.SegmentRef(id,sources.iterator().next(),Role.JOURNAL.fileName(id),range[0],range[1],range[2],range[3],partial[0]||!ended[0],"LEGACY_OBSERVED")),partial[0]||!ended[0],"LEGACY_OBSERVED");
                        try(var old=catalog.view(viewId)){
                            if(old!=null){viewId=UUID.randomUUID();if(grouping!=null)grouping=new MatchManifest(viewId,1,"RECORDED",grouping.rounds(),grouping.segments(),grouping.partial(),grouping.reason());}
                            adopted=record;adoptedView=new View(viewId,1,record.createdMillis(),List.of(id),List.copyOf(sources),grouping,false,record.saved(),false,false,null,"LEGACY_CLOSED_P1_ADOPTED");
                        }
                    }
                    if(owner.sourceCloseUncertain)throw problem(Code.CLOSE_UNCERTAIN,"Legacy semantic reader did not physically close");
                    currentTransaction.metadata.grow(bytes(adopted)+bytes(adoptedView));catalog.write(adopted,0);catalog.write(adoptedView,0);count++;
                }catch(IOException|RuntimeException suspicious){if(owner.sourceCloseUncertain)throw suspicious;/* Unclaimed/suspicious legacy files are preserved; no path is repaired or deleted. */}
                finally{owner.close();}
            }}
        }
        return count;
    }

    /** Explicit recovery creates a separately identified prefix and preserves every byte of the original. */
    public CompletableFuture<Result> recover(UUID id,long expectedRevision){Objects.requireNonNull(id);return submit(()->{try(var transaction=new Transaction()){
        Recording original=recording(id);if(original.revision()!=expectedRevision)throw problem(Code.STALE_REVISION,"Recovery candidate changed");
        if(original.publication()!=Publication.RECOVERY_CANDIDATE)throw problem(Code.STALE_REVISION,"Explicit owned recovery candidate required");
        Role sourceRole=original.files().containsKey(Role.PART)?Role.PART:Role.JOURNAL;
        FileRef sourceRef=original.files().get(sourceRole);if(sourceRef==null)throw problem(Code.NOT_FOUND,"No owned journal prefix");
        UUID recovered=UUID.randomUUID();
        var sourceOwner=new ResourcePermit(id,transaction,transaction.record(id,StorageLeaseRegistry.Mode.WRITE));
        ResourcePermit targetOwner=null;
        try(var scratch=budget.reserve(65536+64)){
            targetOwner=new ResourcePermit(recovered,transaction,transaction.record(recovered,StorageLeaseRegistry.Mode.WRITE));
            sourceOwner.directory=files.pin(placement(original.placement()),false);targetOwner.directory=files.pin(placement(Placement.TEMP),true);
            var sourceDir=sourceOwner.directory;var destination=targetOwner.directory;
            sourceOwner.file=sourceDir.openRead(sourceRole.fileName(id));var source=sourceOwner.file;
            if(!sourceRef.identity().matches(source.identity(sourceRef.bytes(),()->closed)))throw problem(Code.UNSAFE_PATH,"Recovery source identity changed");
            EprjJournalReader.PrefixScan prefix;try(var reader=validationReader(source.path(),sourceOwner::readerClosed)){prefix=reader.prefixScan();}
            if(prefix.validEndOffset()<64||prefix.frameCount()<1)throw problem(Code.IO_FAILED,"No usable complete-frame recovery prefix");
            long end=prefix.validEndOffset();if(prefix.complete())end=footerOffset(source.channel(),end);
            var sources=new LinkedHashSet<UUID>();catalog.views(owner->{if(owner.recordings().contains(id))sources.addAll(owner.sourceMatches());});
            var intent=new Recording(recovered,id,1,now(),Placement.TEMP,Publication.WRITING,Operation.RECOVERING,false,false,false,end,Map.of(),"RECOVERY_COPY_INTENT");catalog.write(intent,0);
            catalog.write(new View(recovered,1,now(),List.of(recovered),List.copyOf(sources),null,false,false,false,false,null,"RECOVERY_COPY_INTENT"),0);
            FileIdentity staged;
            try(var output=destination.createNew(Role.PART.fileName(recovered))){
                ByteBuffer header=ByteBuffer.allocate(64);source.channel().position(0);readFully(source.channel(),header);Header oldHeader=EprjWire.decodeHeader(header.array());
                writeFully(output.channel(),ByteBuffer.wrap(EprjWire.encodeHeader(new Header(recovered,oldHeader.createdMillis(),oldHeader.protocolId(),oldHeader.requiredFlags()))));
                ByteBuffer buffer=ByteBuffer.allocate(65536);long offset=64;source.channel().position(64);
                while(offset<end){if(closed)throw problem(Code.CANCELLED,"Recovery cancelled; original and owned staging preserved");buffer.clear();buffer.limit((int)Math.min(buffer.capacity(),end-offset));readFully(source.channel(),buffer);buffer.flip();int copied=buffer.remaining();writeFully(output.channel(),buffer);offset+=copied;}
                output.force();staged=output.identity(end,()->closed);confirmed(output.closeReceipt());
            }
            EprjJournalReader.PrefixScan copied;try(var reader=validationReader(destination.path().resolve(Role.PART.fileName(recovered)),targetOwner::readerClosed)){copied=reader.prefixScan();}
            if(copied.complete()||copied.validEndOffset()!=end||!"NO_FOOTER".equals(copied.errorCode()))throw problem(Code.IO_FAILED,"Recovered copy failed exact no-footer validation");
            var moved=destination.move(Role.PART.fileName(recovered),destination,Role.JOURNAL.fileName(recovered),staged,null);if(!moved.confirmed())throw problem(Code.IO_FAILED,"Recovered publication remains pending");
            byte[] meta=("{\"schemaVersion\":1,\"recordingId\":\""+recovered+"\",\"status\":\"RECOVERED_PARTIAL\",\"journal\":\""+Role.JOURNAL.fileName(recovered)+"\",\"originalPreserved\":true,\"recoveredBytes\":"+end+"}").getBytes(java.nio.charset.StandardCharsets.UTF_8);
            FileIdentity manifestIdentity;
            try(var manifest=destination.createNew(Role.MANIFEST.fileName(recovered))){writeFully(manifest.channel(),ByteBuffer.wrap(meta));manifest.force();manifestIdentity=manifest.identity(32768,()->closed);confirmed(manifest.closeReceipt());}
            var owned=new EnumMap<Role,FileRef>(Role.class);owned.put(Role.JOURNAL,new FileRef(Role.JOURNAL,moved.identity().size(),moved.identity().sha256(),moved.identity()));owned.put(Role.MANIFEST,new FileRef(Role.MANIFEST,manifestIdentity.size(),manifestIdentity.sha256(),manifestIdentity));
            write(intent,intent.next(Placement.TEMP,Publication.RECOVERED_PARTIAL,Operation.NONE,false,false,false,0,owned,"RECOVERED_PARTIAL_ORIGINAL_PRESERVED"));
            return new Result(Code.OK,"Separate RECOVERED_PARTIAL prefix created; original preserved",recovered,1);
        }finally{if(targetOwner!=null)targetOwner.close();sourceOwner.close();}
    }});}
    private static long footerOffset(java.nio.channels.SeekableByteChannel channel,long end)throws IOException{
        long offset=64;ByteBuffer header=ByteBuffer.allocate(32).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        while(offset<end){channel.position(offset);header.clear();readFully(channel,header);header.flip();long stored=Integer.toUnsignedLong(header.getInt());header.getInt();int type=Short.toUnsignedInt(header.getShort());if(type==51)return offset;
            if(stored>1_048_576||stored+32>end-offset)throw problem(Code.IO_FAILED,"Verified recovery extent changed");offset+=32+stored;}
        throw problem(Code.IO_FAILED,"Complete journal missing footer offset");
    }

    private static void readFully(java.nio.channels.SeekableByteChannel channel,ByteBuffer bytes)throws IOException{int stalls=0;while(bytes.hasRemaining()){int count=channel.read(bytes);if(count<0)throw new EOFException();if(count==0&&++stalls>16)throw new IOException("No read progress");if(count>0)stalls=0;}}
    private static void writeFully(java.nio.channels.SeekableByteChannel channel,ByteBuffer bytes)throws IOException{int stalls=0;while(bytes.hasRemaining()){int count=channel.write(bytes);if(count==0&&++stalls>16)throw new IOException("No write progress");if(count>0)stalls=0;}}
    @Override public void close(){closed=true;worker.close();}
}
