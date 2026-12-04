package dev.expertpvp.modules;

import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.playback.*;
import dev.expertpvp.replay.storage.*;
import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Lazy bounded navigation worker. Published snapshots keep their verified reader/page leases until closed. */
public final class ReplayNavigationService implements AutoCloseable {
    public final class Selection implements AutoCloseable {
        private final KeyMomentNavigation.Target target;
        private final EprjJournalReader reader;
        private final EprjJournalReader.ReaderSession session;
        private final SeekEngine engine;
        private final List<EprjJournalReader.FrameLease> dictionaries;
        private final ByteBudget.Account references;
        private final SceneSnapshot scene;
        private final Map<Integer,BlockDefinition> blocks;
        private final Map<Integer,TypeDefinition> types;
        private final Map<Integer,EquipmentDescriptor> equipment;
        private final AtomicBoolean released=new AtomicBoolean();
        private Selection(KeyMomentNavigation.Target target,EprjJournalReader reader,EprjJournalReader.ReaderSession session,
                          SeekEngine engine,List<EprjJournalReader.FrameLease> dictionaries,ByteBudget.Account references,SceneSnapshot scene,
                          Map<Integer,BlockDefinition> blocks,Map<Integer,TypeDefinition> types,Map<Integer,EquipmentDescriptor> equipment){
            this.target=target;this.reader=reader;this.session=session;this.engine=engine;this.dictionaries=dictionaries;this.references=references;
            this.scene=scene;this.blocks=Map.copyOf(blocks);this.types=Map.copyOf(types);this.equipment=Map.copyOf(equipment);
        }
        private void live(){if(released.get())throw new IllegalStateException("Navigation selection closed");}
        public KeyMomentNavigation.Target target(){live();return target;}
        public SceneSnapshot scene(){live();return scene;}
        public Map<Integer,BlockDefinition> blocks(){live();return blocks;}
        public Map<Integer,TypeDefinition> types(){live();return types;}
        public Map<Integer,EquipmentDescriptor> equipment(){live();return equipment;}
        private void dispose(){engine.close();session.close();for(var dictionary:dictionaries)dictionary.close();references.close();try{reader.close();}catch(IOException failure){lastError=failure.toString();}synchronized(ReplayNavigationService.this){selections.remove(this);}}
        @Override public void close(){synchronized(ReplayNavigationService.this){if(!released.compareAndSet(false,true))return;worker.execute(this::dispose);}}
    }
    public record Diagnostics(boolean workerStarted,int pending,int activeSelections,long generation,long managedBytes,String lastError){}
    private final Path directory;
    private final ByteBudget budget;
    private final EprjLimits limits;
    private final Set<Selection> selections=Collections.newSetFromMap(new IdentityHashMap<>());
    private final AtomicLong generation=new AtomicLong();
    private ThreadPoolExecutor worker;
    private int pending;
    private boolean closed;
    private volatile String lastError="";
    public ReplayNavigationService(Path directory,ByteBudget budget){this(directory,budget,EprjLimits.DEFAULT);}
    public ReplayNavigationService(Path directory,ByteBudget budget,EprjLimits limits){this.directory=Objects.requireNonNull(directory).toAbsolutePath().normalize();this.budget=Objects.requireNonNull(budget);this.limits=Objects.requireNonNull(limits);}
    public synchronized CompletableFuture<Selection> seek(KeyMomentNavigation.Target target){
        Objects.requireNonNull(target);if(!target.canSeek())return CompletableFuture.failedFuture(new IllegalArgumentException("Moment has details only: "+target.reason()));
        if(closed)return CompletableFuture.failedFuture(new IOException("NAVIGATION_CLOSED"));
        if(pending>=2||selections.size()>=2)return CompletableFuture.failedFuture(new IOException("NAVIGATION_ADMISSION_LIMIT"));
        if(worker==null)worker=new ThreadPoolExecutor(1,1,0,TimeUnit.MILLISECONDS,new ArrayBlockingQueue<>(8),task->{Thread thread=new Thread(task,"ExpertPvP replay navigation");thread.setDaemon(true);return thread;},new ThreadPoolExecutor.AbortPolicy());
        long request=generation.incrementAndGet();pending++;CompletableFuture<Selection> result=new CompletableFuture<>();
        worker.execute(()->{
            Selection selection=null;
            try{
                if(stale(request)||result.isCancelled())throw new CancellationException("Superseded navigation");selection=open(target);
                synchronized(ReplayNavigationService.this){if(stale(request)||result.isCancelled()){selection.released.set(true);selection.dispose();selection=null;throw new CancellationException("Superseded navigation");}selections.add(selection);}
                if(!result.complete(selection)){selection.released.set(true);selection.dispose();}
            }catch(Exception failure){lastError=failure.toString();result.completeExceptionally(failure);}
            finally{synchronized(ReplayNavigationService.this){pending--;}}
        });return result;
    }
    private synchronized boolean stale(long request){return closed||generation.get()!=request;}
    private Selection open(KeyMomentNavigation.Target target)throws IOException{
        Path file=directory.resolve(target.fileName()).normalize();if(!file.getParent().equals(directory))throw new IOException("NAVIGATION_PATH");
        safePath(directory,true);safePath(file,false);
        EprjJournalReader reader=new EprjJournalReader(file,limits,budget);EprjJournalReader.ReaderSession session=null;SeekEngine engine=null;
        List<EprjJournalReader.FrameLease> held=new ArrayList<>();ByteBudget.Account references=budget.account();
        try{
            if(!reader.header().recordingId().equals(target.recordingId()))throw new IOException("NAVIGATION_RECORDING_ID_MISMATCH");
            session=reader.openSession();engine=new SeekEngine(session,reader.seekIndex());
            Map<Integer,BlockDefinition> blocks=new HashMap<>();Map<Integer,TypeDefinition> types=new HashMap<>();Map<Integer,EquipmentDescriptor> equipment=new HashMap<>();
            for(int index=0;index<reader.frameCount();index++){
                int type=reader.frames().get(index).rawType();if(type!=FrameType.BLOCK_DICTIONARY.id()&&type!=FrameType.ENTITY_TYPE_DICTIONARY.id()&&type!=FrameType.EQUIPMENT_DICTIONARY.id())continue;
                var lease=reader.leaseFrame(index);held.add(lease);references.grow(64);
                if(lease.frame().payload() instanceof BlockDictionary dictionary){references.grow(dictionary.entries().size()*96L);for(var entry:dictionary.entries())blocks.put(entry.id(),entry);}
                else if(lease.frame().payload() instanceof TypeDictionary dictionary){references.grow(dictionary.entries().size()*96L);for(var entry:dictionary.entries())types.put(entry.id(),entry);}
                else if(lease.frame().payload() instanceof EquipmentDictionary dictionary){references.grow(dictionary.entries().size()*96L);for(var entry:dictionary.entries())equipment.put(entry.id(),entry.descriptor());}
            }
            Stamp cursor=new Stamp(target.timeUs(),target.eventSeq()==null?Long.MAX_VALUE:target.eventSeq(),Long.MAX_VALUE);
            var result=engine.execute(engine.begin(cursor,null));if(!result.published()||result.scene()==null)throw new IOException("NAVIGATION_NOT_PUBLISHED");
            return new Selection(target,reader,session,engine,held,references,result.scene(),blocks,types,equipment);
        }catch(IOException|RuntimeException failure){if(engine!=null)engine.close();if(session!=null)session.close();for(var dictionary:held)dictionary.close();references.close();try{reader.close();}catch(IOException cleanup){failure.addSuppressed(cleanup);}throw failure;}
    }
    private static void safePath(Path path,boolean directory)throws IOException{
        if(directory){Path current=path.getRoot();for(Path component:path){current=current.resolve(component);safeEntry(current,true);}}
        else safeEntry(path,false);
    }
    private static void safeEntry(Path path,boolean directory)throws IOException{
        var attributes=Files.readAttributes(path,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
        if(attributes.isSymbolicLink()||attributes.isOther()||directory&&!attributes.isDirectory()||!directory&&!attributes.isRegularFile()
            ||!path.toRealPath().equals(path.toRealPath(LinkOption.NOFOLLOW_LINKS)))throw new IOException("NAVIGATION_UNSAFE_PATH");
    }
    public synchronized Diagnostics diagnostics(){return new Diagnostics(worker!=null,pending,selections.size(),generation.get(),budget.used(),lastError);}
    @Override public synchronized void close(){if(closed)return;closed=true;generation.incrementAndGet();for(var selection:List.copyOf(selections))selection.close();if(worker!=null)worker.shutdown();}
}
