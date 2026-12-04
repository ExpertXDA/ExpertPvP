package dev.expertpvp.replay.player;

import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.playback.*;
import dev.expertpvp.replay.storage.*;
import dev.expertpvp.replay.storage.fs.FileIdentity;
import dev.expertpvp.replay.storage.library.ReplayStorageService.ReadPermit;
import dev.expertpvp.replay.storage.library.StorageModel.Publication;
import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.CompletableFuture;
import java.util.function.*;

/** Worker-owned validated source. No game objects, simulation, or network operations. */
public final class ReplayFileSource {
    // One reader session reserves16MiB. Two admitted6MiB roots leave4MiB for COW/selection/hash transients;
    // decoded source pages and dictionaries are independently leased and charged to the shared budget.
    public static final SceneMaterializer.Limits PLAYER_SCENE_LIMITS=new SceneMaterializer.Limits(512,256,256,128,1024,6L*1024*1024);
    public record Info(Path path,Header header,Stamp first,Stamp last,int observedTicks,List<TimedEvent> boundaries,Map<UUID,String> names,Set<UUID> participants,Publication publication){
        public Info{boundaries=List.copyOf(boundaries);names=Map.copyOf(names);participants=Set.copyOf(participants);}
        public boolean recoveredPartial(){return publication==Publication.RECOVERED_PARTIAL;}
    }
    /** Immutable snapshot pair. Closing schedules retirement; it never performs client-thread disk IO. */
    public final class Selection implements AutoCloseable {
        private final EprjJournalReader.ReaderSession session;
        private final SceneSnapshot before,after;
        private final Stamp selected;
        private final String beforeHash,afterHash;
        private final WorldContentIdentity worldIdentity;
        private final AtomicBoolean closed=new AtomicBoolean();
        private Selection(EprjJournalReader.ReaderSession session,SceneSnapshot before,SceneSnapshot after,Stamp selected){this.session=session;this.before=before;this.after=after;this.selected=selected;beforeHash=before.canonicalHash();afterHash=after==null?null:after.canonicalHash();worldIdentity=WorldContentIdentity.compute(reader.header().recordingId(),before);references++;}
        private void live(){if(closed.get())throw new IllegalStateException("Player selection closed");}
        public SceneSnapshot before(){live();return before;}public SceneSnapshot after(){live();return after;}public Stamp selected(){live();return selected;}
        public String beforeHash(){live();return beforeHash;}public String afterHash(){live();return afterHash;}
        public WorldContentIdentity worldIdentity(){live();return worldIdentity;}
        public Map<Integer,BlockDefinition> blocks(){live();return blocksView;}public Map<Integer,TypeDefinition> types(){live();return typesView;}public Map<Integer,EquipmentDescriptor> equipment(){live();return equipmentView;}
        @Override public void close(){if(closed.compareAndSet(false,true))try{retire.accept(()->{session.close();release();});}catch(RuntimeException failure){closed.set(false);throw failure;}}
    }
    private final Thread owner=Thread.currentThread();
    private EprjJournalReader reader;
    private ObservedTickIndex ticks;
    private ByteBudget.Account dictionaryReferences;
    private final List<EprjJournalReader.FrameLease> dictionaryFrames=new ArrayList<>();
    private final Consumer<Runnable> retire;
    private final Runnable disposed;
    /** Closed test seam for actual channel-close fault tests; production uses only ReadPermit. */
    interface ManagedReadLease {
        Path path();UUID recordingId();FileIdentity expectedIdentity();Publication publication();
        void close();void retainCloseUncertain(String detail);CompletableFuture<Void> closedFuture();boolean confirmedClosed();
    }
    private final ManagedReadLease managed;
    private final AtomicBoolean retirementStarted=new AtomicBoolean(),disposalReported=new AtomicBoolean();
    private volatile boolean cleanupComplete,readerCloseReported,readerCloseConfirmed;
    private boolean recovered;
    private Map<Integer,BlockDefinition> blocks=new HashMap<>();
    private Map<Integer,TypeDefinition> types=new HashMap<>();
    private Map<Integer,EquipmentDescriptor> equipment=new HashMap<>();
    private Map<Integer,BlockDefinition> blocksView=Map.of();
    private Map<Integer,TypeDefinition> typesView=Map.of();
    private Map<Integer,EquipmentDescriptor> equipmentView=Map.of();
    private Info info;private int references=1;private boolean anchorClosed,fullyClosed;
    public ReplayFileSource(Path path,ByteBudget budget,BooleanSupplier cancelled,Consumer<Runnable> retire,Runnable disposed)throws IOException{
        this(path,null,budget,cancelled,retire,disposed,input->java.nio.channels.FileChannel.open(input,StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS));
    }
    public ReplayFileSource(ReadPermit permit,ByteBudget budget,BooleanSupplier cancelled,Consumer<Runnable> retire,Runnable disposed)throws IOException{
        this(lease(Objects.requireNonNull(permit)),budget,cancelled,retire,disposed,input->java.nio.channels.FileChannel.open(input,StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS));
    }
    private static ManagedReadLease lease(ReadPermit permit){return new ManagedReadLease(){
        public Path path(){return permit.path();}public UUID recordingId(){return permit.recordingId();}public FileIdentity expectedIdentity(){return permit.expectedIdentity();}public Publication publication(){return permit.publication();}
        public void close(){permit.close();}public void retainCloseUncertain(String detail){permit.retainCloseUncertain(detail);}public CompletableFuture<Void> closedFuture(){return permit.closedFuture();}public boolean confirmedClosed(){return permit.confirmedClosed();}
    };}
    ReplayFileSource(ManagedReadLease permit,ByteBudget budget,BooleanSupplier cancelled,Consumer<Runnable> retire,Runnable disposed,EprjJournalReader.ChannelOpener opener)throws IOException{
        this(permit.path(),permit,budget,cancelled,retire,disposed,opener);
    }
    private ReplayFileSource(Path path,ManagedReadLease managed,ByteBudget budget,BooleanSupplier cancelled,Consumer<Runnable> retire,Runnable disposed,EprjJournalReader.ChannelOpener opener)throws IOException{
        Objects.requireNonNull(path);this.retire=Objects.requireNonNull(retire);this.disposed=Objects.requireNonNull(disposed);this.managed=managed;
        try{
            check(cancelled);if(managed==null)safeFile(path.toAbsolutePath().normalize());
            else if(managed.confirmedClosed()||managed.publication()!=Publication.READY&&managed.publication()!=Publication.RECOVERED_PARTIAL)throw new EprjException("MANAGED_ADMISSION","Запись недоступна для воспроизведения");
            reader=new EprjJournalReader(path,EprjLimits.DEFAULT,budget,opener,this::readerClosed);
            if(managed!=null&&!reader.header().recordingId().equals(managed.recordingId()))throw new EprjException("MANAGED_IDENTITY","UUID записи не совпадает с READ permit");
            recovered=managed!=null&&managed.publication()==Publication.RECOVERED_PARTIAL;
            if(recovered){var identity=managed.expectedIdentity();reader.authorizeRecoveredPrefix(new EprjJournalReader.RecoveredPrefix(managed.recordingId(),identity.size(),identity.sha256()),cancelled);}
            else if(reader.status()!=EprjJournalReader.Status.READY)throw new EprjException("NOT_READY","Незавершённая запись: сначала требуется восстановление");
            ticks=new ObservedTickIndex(budget);dictionaryReferences=budget.account();
            Stamp first=null,last=null;List<TimedEvent> boundaries=new ArrayList<>();Map<UUID,String> names=new HashMap<>();Set<UUID> participants=new LinkedHashSet<>();
            for(int ordinal=0;ordinal<reader.frameCount();ordinal++){
                check(cancelled);var lease=reader.leaseFrame(ordinal);boolean retained=false;
                try{
                    var payload=lease.frame().payload();
                    if(payload instanceof BlockDictionary dictionary){dictionaryReferences.grow(96L*dictionary.entries().size()+64);for(var entry:dictionary.entries())blocks.put(entry.id(),entry);retained=true;}
                    else if(payload instanceof TypeDictionary dictionary){dictionaryReferences.grow(96L*dictionary.entries().size()+64);for(var entry:dictionary.entries())types.put(entry.id(),entry);retained=true;}
                    else if(payload instanceof EquipmentDictionary dictionary){dictionaryReferences.grow(96L*dictionary.entries().size()+64);for(var entry:dictionary.entries())equipment.put(entry.id(),entry.descriptor());retained=true;}
                    else if(payload instanceof EventBatch batch)for(var event:batch.events()){
                        if(first==null)first=event.stamp();last=event.stamp();ticks.accept(last);
                        if(event.event() instanceof EntitySpawn spawn&&spawn.participantUuid()!=null&&participants.size()<256&&participants.add(spawn.participantUuid()))dictionaryReferences.grow(96);
                        if(event.event() instanceof MatchRoundEvent boundary){
                            if(boundaries.size()>=8192)throw new EprjException("PLAYER_BOUNDARIES","Слишком много границ в одном файле");dictionaryReferences.grow(512+boundary.participants().size()*768L);boundaries.add(event);
                            for(var participant:boundary.participants())if(participant.uuid()!=null&&participant.displayName()!=null){if(!names.containsKey(participant.uuid())&&names.size()>=4096)throw new IOException("Слишком много участников в файле");names.put(participant.uuid(),participant.displayName());}
                        }
                    }
                    if(retained)dictionaryFrames.add(lease);
                }finally{if(!retained)lease.close();}
            }
            check(cancelled);if(first==null)throw new IOException("Запись не содержит наблюдаемых состояний");
            blocksView=Map.copyOf(blocks);typesView=Map.copyOf(types);equipmentView=Map.copyOf(equipment);blocks=null;types=null;equipment=null;
            info=new Info(path.toAbsolutePath().normalize(),reader.header(),first,last,ticks.size(),boundaries,names,participants,recovered?Publication.RECOVERED_PARTIAL:Publication.READY);
        }catch(IOException|RuntimeException failure){try{closeResources();}catch(RuntimeException cleanup){failure.addSuppressed(cleanup);}throw failure;}
    }
    private static void check(BooleanSupplier cancelled)throws InterruptedIOException{if(cancelled.getAsBoolean()||Thread.currentThread().isInterrupted())throw new InterruptedIOException("Загрузка отменена");}
    private void owner(){if(Thread.currentThread()!=owner)throw new IllegalStateException("Replay source outside reader worker");}
    public Info info(){return info;}
    /** Tick index is immutable after construction; callers stop querying before closing the source anchor. */
    public Optional<Stamp> nextTick(Stamp cursor){return ticks.next(cursor);}
    public Optional<Stamp> previousTick(Stamp cursor){return ticks.previous(cursor);}
    public Selection seek(Stamp target,BooleanSupplier cancelled)throws IOException{
        owner();if(fullyClosed||anchorClosed)throw new IOException("Запись закрыта");check(cancelled);
        EprjJournalReader.ReaderSession session=recovered?reader.openRecoveredSession():reader.openSession();
        try{
            var checkpoint=reader.seekIndex().floor(target,null).orElse(null);var materializer=new SceneMaterializer(session.pages(),PLAYER_SCENE_LIMITS);
            Stamp restored=null;if(checkpoint!=null){var state=session.readCheckpoint(checkpoint);materializer.restore(state);restored=state.stamp();}
            Stamp future=ticks.next(target).orElse(null);SceneSnapshot before=null;long scanned=0;
            try(var cursor=session.eventsAfter(checkpoint)){
                while(cursor.hasNext()){
                    check(cancelled);var event=cursor.next();if(++scanned>1_000_000)throw new IOException("Перемотка превысила предел событий");
                    if(restored!=null&&event.stamp().compareTo(restored)<=0)continue;
                    if(event.stamp().compareTo(target)>0&&before==null){before=materializer.snapshotAt(target);if(future==null)break;}
                    if(future!=null&&event.stamp().compareTo(future)>0)break;
                    if(event.stamp().compareTo(target)<=0||future!=null)materializer.accept(event);
                }
            }
            check(cancelled);if(before==null)before=materializer.snapshotAt(target);
            SceneSnapshot after=future==null?null:materializer.snapshotAt(future);return new Selection(session,before,after,target);
        }catch(UncheckedIOException failure){session.close();throw failure.getCause();}
        catch(IOException|RuntimeException failure){session.close();throw failure;}
    }
    public void closeAnchor(){owner();if(anchorClosed)return;anchorClosed=true;release();}
    private void release(){owner();if(--references<0)throw new IllegalStateException("Replay lease underflow");if(references==0)closeResources();}
    private void readerClosed(boolean confirmed,IOException failure){
        readerCloseReported=true;readerCloseConfirmed=confirmed;
        if(!confirmed&&managed!=null)managed.retainCloseUncertain("Replay reader physical close unconfirmed: "+failure);
        notifyDisposed();
    }
    private void notifyDisposed(){
        if(!cleanupComplete||!readerCloseConfirmed)return;
        if(managed==null){if(disposalReported.compareAndSet(false,true))disposed.run();return;}
        if(retirementStarted.compareAndSet(false,true)){
            managed.close();managed.closedFuture().whenComplete((ignored,failure)->{if(failure==null&&managed.confirmedClosed()&&disposalReported.compareAndSet(false,true))disposed.run();});
        }
    }
    private void closeResources(){
        if(fullyClosed)return;fullyClosed=true;RuntimeException first=null;
        try{if(ticks!=null)ticks.close();}catch(RuntimeException failure){first=failure;}
        for(var frame:dictionaryFrames)try{frame.close();}catch(RuntimeException failure){if(first==null)first=failure;else first.addSuppressed(failure);}dictionaryFrames.clear();
        if(blocks!=null)blocks.clear();if(types!=null)types.clear();if(equipment!=null)equipment.clear();blocksView=Map.of();typesView=Map.of();equipmentView=Map.of();
        try{if(dictionaryReferences!=null)dictionaryReferences.close();}catch(RuntimeException failure){if(first==null)first=failure;else first.addSuppressed(failure);}
        boolean memoryReleased=first==null;
        try{if(reader!=null)reader.close();else if(!readerCloseReported)readerCloseConfirmed=true;}catch(IOException|RuntimeException failure){RuntimeException wrapped=failure instanceof RuntimeException runtime?runtime:new UncheckedIOException((IOException)failure);if(first==null)first=wrapped;else first.addSuppressed(wrapped);}
        finally{cleanupComplete=memoryReleased;notifyDisposed();}
        if(first!=null)throw first;
    }
    private static void safeFile(Path file)throws IOException{
        Path current=file.getRoot();for(Path component:file){current=current.resolve(component);var attributes=Files.readAttributes(current,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
            boolean last=current.equals(file);if(attributes.isSymbolicLink()||attributes.isOther()||last&&!attributes.isRegularFile()||!last&&!attributes.isDirectory()||!current.toRealPath().equals(current.toRealPath(LinkOption.NOFOLLOW_LINKS)))throw new IOException("Небезопасный путь записи");}
    }
}
