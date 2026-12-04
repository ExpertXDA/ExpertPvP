package dev.expertpvp.replay.capture;

import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.storage.*;
import dev.expertpvp.timeline.EventTimeline;
import dev.expertpvp.timeline.TimelineStamp;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.function.LongSupplier;
import static dev.expertpvp.replay.capture.CaptureCommands.*;

/** Explicit test/controller capture session. Construction/OFF creates no worker, queue or capture buffer. */
public final class CaptureCoordinator implements CaptureSink,AutoCloseable {
    private final Thread owner=Thread.currentThread();
    private final CaptureSettings settings;private final LongSupplier nanoClock;private final FrameSink.Factory factory;private final ByteBudget suppliedBudget;private final EventTimeline timeline;
    private CaptureProducer producer;private Control control;private Thread worker;
    public CaptureCoordinator(){this(CaptureSettings.DEFAULT);}
    public CaptureCoordinator(CaptureSettings settings){this(settings,System::nanoTime,FrameSink.JOURNAL);}
    public CaptureCoordinator(CaptureSettings settings,LongSupplier nanoClock){this(settings,nanoClock,FrameSink.JOURNAL);}
    public CaptureCoordinator(CaptureSettings settings,LongSupplier nanoClock,FrameSink.Factory factory){this(settings,nanoClock,factory,null);}
    public CaptureCoordinator(CaptureSettings settings,LongSupplier nanoClock,FrameSink.Factory factory,ByteBudget sharedBudget){
        this(settings,nanoClock,factory,sharedBudget,null);
    }
    public CaptureCoordinator(CaptureSettings settings,LongSupplier nanoClock,FrameSink.Factory factory,ByteBudget sharedBudget,EventTimeline timeline){
        this.settings=Objects.requireNonNull(settings);this.nanoClock=Objects.requireNonNull(nanoClock);this.factory=Objects.requireNonNull(factory);suppliedBudget=sharedBudget;this.timeline=timeline;
    }
    /** Future signals worker startup only. Game callbacks must remain on the caller's client executor. */
    public CompletableFuture<Void> start(StartRequest request){return start(request,List.of(),0);}
    public CompletableFuture<Void> start(StartRequest request,long clientTickSeq){return start(request,List.of(),clientTickSeq);}
    /** Already allocated MATCH-only opening boundaries precede the initial dictionary/epoch, without backdating. */
    public CompletableFuture<Void> start(StartRequest request,List<TimedEvent> prelude){
        Objects.requireNonNull(prelude);if(prelude.size()>64)throw new IllegalArgumentException("Prelude cap64");long tick=0;for(TimedEvent event:prelude)tick=Math.max(tick,event.stamp().clientTickSeq());return start(request,prelude,tick);
    }
    public CompletableFuture<Void> start(StartRequest request,List<TimedEvent> prelude,long clientTickSeq){
        Objects.requireNonNull(request);Objects.requireNonNull(prelude);
        if(clientTickSeq<0||prelude.size()>64||!prelude.isEmpty()&&timeline==null)throw new IllegalArgumentException("Prelude requires shared timeline and at most64 entries");
        for(TimedEvent timed:prelude){
            if(!(timed.event() instanceof MatchRoundEvent match)||match.epochId()!=null
                    ||timed.stamp().clientTickSeq()>clientTickSeq||match.participants().stream().anyMatch(p->p.track()!=null||p.uuid()==null))throw new IllegalArgumentException("Prelude must be MATCH-only without epoch/track references and not after initial tick");
        }
        prelude=List.copyOf(prelude);reap();
        if(producer!=null||control!=null&&!control.finished.isDone())throw new IllegalStateException("Previous capture session is still active/sealing");
        ByteBudget budget=suppliedBudget==null?new ByteBudget(settings.storageLimits().managedBytes()):suppliedBudget;
        if(budget.limit()>settings.storageLimits().managedBytes())throw new IllegalArgumentException("Shared budget exceeds capture policy");
        Mailbox mailbox=new Mailbox(settings.queueBytes(),budget);Control next=new Control(budget,mailbox);control=next;
        try{
            producer=new CaptureProducer(settings,Thread.currentThread(),nanoClock,budget,mailbox,next,timeline);
            producer.initialize(request.initialEpoch(),prelude,clientTickSeq);
            CaptureWorker job=new CaptureWorker(request,settings,factory,budget,mailbox,next);
            worker=new Thread(job,"ExpertPvP capture writer "+request.header().recordingId());worker.setDaemon(true);worker.start();
        }catch(Exception failure){
            next.failed(CaptureStatus.INCOMPLETE,"STARTUP: "+failure);if(producer!=null){producer.close();producer=null;}else next.releaseProducer();
            mailbox.closeAndDiscard();next.started.completeExceptionally(failure);
            next.workerFinished(CaptureStatus.INCOMPLETE,null,partOf(request.targetEprj()),manifestOf(request.targetEprj()),"STARTUP: "+failure);
        }
        reap();return next.started;
    }
    private static Path partOf(Path target){return target.resolveSibling(target.getFileName()+".part");}
    private static Path manifestOf(Path target){String filename=target.getFileName().toString();String stem=filename.endsWith(".eprj")?filename.substring(0,filename.length()-5):filename;return target.resolveSibling(stem+".json");}
    /** Nonblocking on the client thread. Completion means client buffers and worker resources were retired. */
    public CompletableFuture<CaptureResult> finish(Reason reason){
        Objects.requireNonNull(reason);CaptureProducer live=producer;Control finishing=control;
        if(live!=null){live.finish(reason);if(producer==live)producer=null;}
        if(finishing==null)return CompletableFuture.completedFuture(new CaptureResult(CaptureStatus.OFF,null,null,null,"Capture was never started",CaptureTelemetry.DISABLED));
        reap();return finishing.finished;
    }
    public CompletableFuture<CaptureResult> completion(){
        reap();return control==null?CompletableFuture.completedFuture(new CaptureResult(CaptureStatus.OFF,null,null,null,"Capture was never started",CaptureTelemetry.DISABLED)):control.finished;
    }
    public CaptureStatus status(){reap();return control==null?CaptureStatus.OFF:control.status;}
    public CaptureTelemetry telemetry(){reap();return producer==null?(control==null?CaptureTelemetry.DISABLED:control.snapshot()):producer.telemetry();}
    public boolean workerAlive(){return worker!=null&&worker.isAlive();}
    public ByteBudget sharedBudget(){return control==null?suppliedBudget:control.budget;}
    /** Exact admitted event tail, including after failure/reap; snapshot allocation only on explicit owner query. */
    public CaptureContext lastAcceptedContext(){
        if(Thread.currentThread()!=owner)throw new IllegalStateException("Accepted capture context outside client owner");
        Control saved=control;if(saved==null||saved.lastAcceptedStamp==null)return CaptureContext.DISABLED;
        Stamp stamp=saved.lastAcceptedStamp;EpochSpec epoch=saved.lastAcceptedEpoch;
        return new CaptureContext(saved.lastAcceptedEpochId,epoch==null?"":epoch.dimensionKey(),epoch==null?0:epoch.originX(),epoch==null?0:epoch.originY(),epoch==null?0:epoch.originZ(),stamp.timeUs(),stamp.eventSeq(),stamp.clientTickSeq(),epoch==null?null:epoch.roundId());
    }
    /** Transfer existing partial buffers while the client source is still live, without committing or new native reads. */
    public void prepareFinish(){
        if(Thread.currentThread()!=owner)throw new IllegalStateException("Capture preparation outside client owner");
        CaptureProducer live=producer;if(live!=null){live.prepareFinish();reap();}
    }
    private void reap(){
        CaptureProducer live=producer;
        if(live!=null&&live.owner()&&(!live.active()||control.workerTerminated)){live.close();if(producer==live)producer=null;}
        if(control!=null&&control.workerTerminated&&producer==null&&worker!=null&&!worker.isAlive())worker=null;
    }
    @Override public boolean active(){CaptureProducer live=producer;if(live==null)return false;if(!live.active()){reap();return false;}return true;}
    @Override public CaptureContext context(){CaptureProducer live=producer;if(live==null)return CaptureContext.DISABLED;CaptureContext result=live.context();reap();return result;}
    @Override public int blockState(String key,Map<String,String> properties){CaptureProducer live=producer;if(live==null)return 0;int value=live.blockState(key,properties);reap();return value;}
    @Override public int entityType(String typeKey,String adapterKey,int adapterVersion,long capabilityMask){CaptureProducer live=producer;if(live==null)return 0;int value=live.entityType(typeKey,adapterKey,adapterVersion,capabilityMask);reap();return value;}
    @Override public int equipment(EquipmentDescriptor descriptor){CaptureProducer live=producer;if(live==null)return 0;int value=live.equipment(descriptor);reap();return value;}
    @Override public long nextTrackId(){CaptureProducer live=producer;if(live==null)return 0;long value=live.nextTrackId();reap();return value;}
    @Override public SectionRef acquireSection(SectionPos position,SectionSource source){CaptureProducer live=producer;if(live==null)return null;SectionRef value=live.acquire(position,source);reap();return value;}
    @Override public void invalidateSection(SectionRef section,Reason reason){CaptureProducer live=producer;if(live!=null){live.unload(section,reason);reap();}}
    @Override public SectionRef replaceSection(SectionPos position,SectionSource source){CaptureProducer live=producer;if(live==null)return null;SectionRef value=live.replace(position,source);reap();return value;}
    @Override public void unloadSection(SectionRef section,Reason reason){invalidateSection(section,reason);}
    @Override public void auxChanged(SectionRef section){CaptureProducer live=producer;if(live!=null){live.auxChanged(section);reap();}}
    @Override public boolean blockCommit(SectionRef section,int localIndex,int before,int after,Provenance provenance){CaptureProducer live=producer;if(live==null)return false;boolean value=live.blockCommit(section,localIndex,before,after,provenance);reap();return value;}
    @Override public boolean emit(Event event){CaptureProducer live=producer;if(live==null)return false;try{boolean value=live.emit(event);reap();return value;}catch(RuntimeException failure){live.fail(Reason.UNSPECIFIED,"CAPTURE_EVENT: "+failure);reap();return false;}}
    /** Uses the exact shared semantic stamp; it never allocates a second identity. */
    public boolean emitStamped(TimelineStamp stamp,Event event){CaptureProducer live=producer;if(live==null)return false;try{boolean value=live.emitStamped(stamp,event);reap();return value;}catch(RuntimeException failure){live.fail(Reason.UNSPECIFIED,"CAPTURE_STAMPED_EVENT: "+failure);reap();return false;}}
    @Override public boolean worldChanged(String dimension,long originX,long originY,long originZ,Reason reason){CaptureProducer live=producer;if(live==null)return false;boolean value=live.worldChanged(dimension,originX,originY,originZ,reason);reap();return value;}
    @Override public void fail(Reason reason,String detail){CaptureProducer live=producer;if(live!=null){live.fail(reason,detail);reap();}}
    @Override public long cooperativeNanosRemaining(){CaptureProducer live=producer;return live==null?0:live.cooperativeRemaining();}
    @Override public void runCaptureWork(Runnable action){CaptureProducer live=producer;if(live!=null){live.runWork(Objects.requireNonNull(action));reap();}}
    @Override public void beginTick(long sequence){CaptureProducer live=producer;if(live!=null){live.beginTick(sequence);reap();}}
    @Override public void endTick(){CaptureProducer live=producer;if(live!=null){live.endTick();reap();}}
    @Override public void close(){finish(Reason.MODULE_DISABLED);}
}
