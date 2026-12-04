package dev.expertpvp.replay.player;

import dev.expertpvp.replay.model.EprjModel.Stamp;
import dev.expertpvp.replay.storage.ByteBudget;
import dev.expertpvp.replay.storage.library.ReplayStorageService.ReadPermit;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;

/** Client-owned commands, a serialized reader worker and one unpublished candidate. No live-client references. */
public final class ReplayPlayerController implements AutoCloseable {
    public enum State {EMPTY,LOADING,SEEKING,READY,ERROR,CLOSED}
    public enum IoPhase {BEFORE_OPEN,AFTER_VERIFICATION,BEFORE_SEEK,BEFORE_PUBLICATION}
    @FunctionalInterface public interface IoHook {void at(IoPhase phase,BooleanSupplier cancelled)throws Exception;IoHook NONE=(phase,cancelled)->{};}
    public record Diagnostics(State state,long sourceGeneration,long controlGeneration,long requestedUs,long presentedUs,
                              int openSources,boolean workerStarted,boolean workPending,long managedBytes,long managedPeakBytes,String error){}
    private record Open(Path path,ReadPermit permit,Stamp initial,long generation,long control){}
    private record Seek(Stamp target,long generation,long control){}
    private record Candidate(ReplayFileSource.Selection selection,long generation,long control){}
    private final Thread client=Thread.currentThread();
    private final ByteBudget budget;
    private final IoHook hook;
    private final PlaybackClock clock=new PlaybackClock();
    private final AtomicLong generation=new AtomicLong(),control=new AtomicLong();
    private final AtomicReference<Open> wantedOpen=new AtomicReference<>();
    private final AtomicReference<Seek> wantedSeek=new AtomicReference<>();
    private final AtomicReference<Candidate> publication=new AtomicReference<>();
    private final AtomicBoolean scheduled=new AtomicBoolean();
    private final AtomicInteger openSources=new AtomicInteger();
    private final AtomicInteger managedPermits=new AtomicInteger();
    private final Set<ReadPermit> heldPermits=Collections.newSetFromMap(new IdentityHashMap<>());
    private final Object publicationLock=new Object();
    private volatile State state=State.EMPTY;
    private volatile ReplayFileSource active;
    private volatile ReplayFileSource.Info info;
    private volatile long activeGeneration=-1;
    private volatile String error="";
    private volatile boolean closed;
    private ThreadPoolExecutor worker;
    private volatile Thread readerThread;
    private boolean anchorCloseQueued;
    private Stamp presented;
    private boolean rangeConfigured;
    private long lastAutomaticNanos=Long.MIN_VALUE,requestedUs;
    public ReplayPlayerController(ByteBudget budget){this(budget,IoHook.NONE);}
    public ReplayPlayerController(ByteBudget budget,IoHook hook){this.budget=Objects.requireNonNull(budget);this.hook=Objects.requireNonNull(hook);}
    private void client(){if(Thread.currentThread()!=client)throw new IllegalStateException("Player control outside client owner");}
    private synchronized ThreadPoolExecutor executor(){
        if(worker==null){worker=new ThreadPoolExecutor(1,1,0,TimeUnit.MILLISECONDS,new ArrayBlockingQueue<>(32),task->{Thread thread=new Thread(task,"ExpertPvP replay player reader");thread.setDaemon(true);readerThread=thread;return thread;},new ThreadPoolExecutor.AbortPolicy());}
        return worker;
    }
    public void open(Path path,Stamp initial){
        open(Objects.requireNonNull(path),null,initial);
    }
    /** Ownership transfers immediately; an obsolete unused permit is asynchronously retired. */
    public void open(ReadPermit permit,Stamp initial){
        client();Objects.requireNonNull(permit);track(permit);if(closed){permit.close();throw new IllegalStateException("Player closed");}
        open(permit.path(),permit,initial);
    }
    private void track(ReadPermit permit){
        synchronized(heldPermits){if(!heldPermits.add(permit))throw new IllegalArgumentException("READ permit already transferred");managedPermits.incrementAndGet();}
        permit.closedFuture().whenComplete((ignored,failure)->{
            if(failure==null&&permit.confirmedClosed()){synchronized(heldPermits){heldPermits.remove(permit);managedPermits.decrementAndGet();}}
            else error="READ permit close не подтверждён: "+failure;
            shutdownIfReleased();
        });
    }
    private void open(Path path,ReadPermit permit,Stamp initial){
        client();if(closed)throw new IllegalStateException("Player closed");
        synchronized(publicationLock){long source=generation.incrementAndGet(),revision=control.incrementAndGet();error="";info=null;state=State.LOADING;clock.paused(true);presented=null;rangeConfigured=false;
            dropPublication();wantedSeek.set(null);Open obsolete=wantedOpen.getAndSet(new Open(path.toAbsolutePath().normalize(),permit,initial,source,revision));if(obsolete!=null&&obsolete.permit()!=null)obsolete.permit().close();}schedule();
    }
    private void schedule(){if(!closed&&scheduled.compareAndSet(false,true))try{executor().execute(this::work);}catch(RejectedExecutionException failure){scheduled.set(false);error="Очередь чтения переполнена";state=State.ERROR;}}
    private boolean stale(long source,long revision){return closed||generation.get()!=source||control.get()!=revision;}
    private void retire(Runnable action){
        Runnable cleanup=()->{try{action.run();}catch(RuntimeException failure){error="Освобождение записи: "+failure;}finally{shutdownIfReleased();}};
        if(Thread.currentThread()==readerThread)cleanup.run();else executor().execute(cleanup);
    }
    private void work(){
        long workingGeneration=generation.get(),workingControl=control.get();
        Open opening=null;boolean transferred=false;
        try{
            opening=wantedOpen.getAndSet(null);
            if(opening!=null){
                final Open request=opening;
                ReplayFileSource previous=active;active=null;if(previous!=null)previous.closeAnchor();
                BooleanSupplier cancelled=()->stale(request.generation(),request.control());hook.at(IoPhase.BEFORE_OPEN,cancelled);
                if(cancelled.getAsBoolean())return;openSources.incrementAndGet();if(cancelled.getAsBoolean()){openSources.decrementAndGet();return;}ReplayFileSource created=null;
                AtomicBoolean released=new AtomicBoolean();Runnable disposed=()->{if(released.compareAndSet(false,true))openSources.decrementAndGet();shutdownIfReleased();};
                transferred=true;
                created=opening.permit()==null?new ReplayFileSource(opening.path(),budget,cancelled,this::retire,disposed):new ReplayFileSource(opening.permit(),budget,cancelled,this::retire,disposed);
                if(cancelled.getAsBoolean()){created.closeAnchor();return;}
                active=created;activeGeneration=opening.generation();info=created.info();hook.at(IoPhase.AFTER_VERIFICATION,cancelled);
                if(cancelled.getAsBoolean())return;
                Stamp target=opening.initial()==null?new Stamp(info.first().timeUs(),Long.MAX_VALUE,Long.MAX_VALUE):clamp(opening.initial(),info);
                wantedSeek.compareAndSet(null,new Seek(target,opening.generation(),opening.control()));
            }
            Seek seek=wantedSeek.getAndSet(null);ReplayFileSource source=active;
            if(seek!=null&&source!=null&&!stale(seek.generation(),seek.control())){
                BooleanSupplier cancelled=()->stale(seek.generation(),seek.control());hook.at(IoPhase.BEFORE_SEEK,cancelled);
                if(cancelled.getAsBoolean())return;ReplayFileSource.Selection selection=source.seek(seek.target(),cancelled);
                try{hook.at(IoPhase.BEFORE_PUBLICATION,cancelled);synchronized(publicationLock){if(cancelled.getAsBoolean()){selection.close();return;}
                    Candidate old=publication.getAndSet(new Candidate(selection,seek.generation(),seek.control()));if(old!=null)old.selection().close();state=State.READY;}
                }catch(Exception failure){selection.close();throw failure;}
            }
        }catch(Exception failure){if(!stale(workingGeneration,workingControl)){error=failure.getMessage()==null?failure.toString():failure.getMessage();state=State.ERROR;}}
        finally{if(opening!=null&&!transferred&&opening.permit()!=null)opening.permit().close();scheduled.set(false);if(!closed&&(wantedOpen.get()!=null||wantedSeek.get()!=null))schedule();shutdownIfReleased();}
    }
    private static Stamp clamp(Stamp target,ReplayFileSource.Info info){
        if(target.timeUs()<info.first().timeUs())return new Stamp(info.first().timeUs(),Long.MAX_VALUE,Long.MAX_VALUE);
        if(target.timeUs()>info.last().timeUs())return info.last();return target;
    }
    public void seek(Stamp target){
        client();if(closed||info==null||activeGeneration!=generation.get())return;Stamp bounded=clamp(Objects.requireNonNull(target),info);clock.seek(bounded.timeUs());request(bounded,true);
    }
    public void seekUs(long timeUs){seek(new Stamp(Math.max(0,timeUs),Long.MAX_VALUE,Long.MAX_VALUE));}
    private void request(Stamp target,boolean explicit){
        synchronized(publicationLock){long revision=explicit?control.incrementAndGet():control.get();requestedUs=target.timeUs();if(explicit){dropPublication();error="";state=State.SEEKING;}
            wantedSeek.set(new Seek(target,generation.get(),revision));}schedule();
    }
    /** Called on the render/client owner; worker results become immutable render-owned selections. */
    public Optional<ReplayFileSource.Selection> poll(){
        client();Candidate candidate;synchronized(publicationLock){candidate=publication.get();if(candidate==null)return Optional.empty();if(stale(candidate.generation(),candidate.control())){dropPublication();return Optional.empty();}publication.set(null);}
        ReplayFileSource.Info current=info;if(current!=null&&!rangeConfigured){clock.range(current.first().timeUs(),current.last().timeUs());clock.seek(candidate.selection().selected().timeUs());rangeConfigured=true;}
        presented=candidate.selection().selected();return Optional.of(candidate.selection());
    }
    public void advance(long monotonicNanos){
        client();if(closed||info==null||!rangeConfigured||activeGeneration!=generation.get())return;if(state==State.ERROR){clock.paused(true);return;}boolean wasPaused=clock.paused();clock.advance(monotonicNanos);
        if(!wasPaused&&clock.paused()){request(new Stamp(clock.timeUs(),Long.MAX_VALUE,Long.MAX_VALUE),true);return;}
        if(!clock.paused()&&(lastAutomaticNanos==Long.MIN_VALUE||monotonicNanos-lastAutomaticNanos>=16_000_000)){
            lastAutomaticNanos=monotonicNanos;request(new Stamp(clock.timeUs(),Long.MAX_VALUE,Long.MAX_VALUE),false);
        }
    }
    public void paused(boolean paused){client();clock.paused(paused);if(info==null||!rangeConfigured)return;if(paused)seekUs(clock.timeUs());else if(clock.timeUs()==clock.endUs())seekUs(clock.startUs());}
    public void speed(double value){client();clock.speed(value);}
    public void stepForward(){client();clock.paused(true);ReplayFileSource current=active;if(current==null||activeGeneration!=generation.get())return;current.nextTick(cursor()).ifPresent(this::seek);}
    public void stepBackward(){
        client();clock.paused(true);ReplayFileSource current=active;if(current==null||activeGeneration!=generation.get())return;Stamp selected=cursor();var previous=current.previousTick(selected);
        if(previous.isPresent()&&selected.eventSeq()==Long.MAX_VALUE&&previous.get().timeUs()==selected.timeUs())previous=current.previousTick(previous.get());previous.ifPresent(this::seek);
    }
    private Stamp cursor(){return presented==null?new Stamp(clock.timeUs(),Long.MAX_VALUE,Long.MAX_VALUE):presented;}
    public PlaybackClock clock(){client();return clock;}public Optional<ReplayFileSource.Info> info(){client();return activeGeneration==generation.get()?Optional.ofNullable(info):Optional.empty();}
    public Optional<Stamp> presentedStamp(){client();return Optional.ofNullable(presented);}
    public Diagnostics diagnostics(){client();return new Diagnostics(state,generation.get(),control.get(),requestedUs,presented==null?-1:presented.timeUs(),openSources.get(),worker!=null,scheduled.get(),budget.used(),budget.peak(),error);}
    public int managedReadPermits(){return managedPermits.get();}
    public boolean resourcesReleased(){return closed&&openSources.get()==0&&managedPermits.get()==0&&!scheduled.get();}
    private void dropPublication(){Candidate old=publication.get();if(old!=null)try{old.selection().close();publication.compareAndSet(old,null);}catch(RuntimeException failure){error="Отложено освобождение кадра: "+failure;}}
    private synchronized void shutdownIfReleased(){if(closed&&openSources.get()==0&&managedPermits.get()==0&&!scheduled.get()&&worker!=null)worker.shutdown();}
    @Override public void close(){
        client();synchronized(publicationLock){if(!closed){closed=true;state=State.CLOSED;generation.incrementAndGet();control.incrementAndGet();info=null;Open obsolete=wantedOpen.getAndSet(null);if(obsolete!=null&&obsolete.permit()!=null)obsolete.permit().close();wantedSeek.set(null);}dropPublication();}
        synchronized(this){if(!anchorCloseQueued&&worker!=null&&!worker.isShutdown())try{retire(()->{ReplayFileSource previous=active;active=null;if(previous!=null)previous.closeAnchor();});anchorCloseQueued=true;}catch(RejectedExecutionException failure){error="Отложено закрытие записи: "+failure;}else shutdownIfReleased();}
    }
}
