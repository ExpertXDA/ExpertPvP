package dev.expertpvp.modules;

import dev.expertpvp.replay.capture.*;
import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.storage.ByteBudget;
import dev.expertpvp.timeline.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/**
 * Client-owned physical segment controller. No analytics, metrics, filesystem reads, joins or future callbacks
 * involving the native driver. Logical match grouping/rotation and manifest publication belong to its caller.
 */
public final class ReplayRecordingController implements AutoCloseable {
    public interface Driver extends AutoCloseable {
        void start();
        void tick();
        Optional<TrackRef> capturedTrack(UUID uuid);
        void setParticipants(Set<UUID> participants);
        @Override void close();
    }
    @FunctionalInterface public interface DriverFactory {
        Driver create(CaptureCoordinator capture,CaptureSettings settings,Set<UUID> participants);
    }
    public record Context(UUID logicalMatchId,UUID recordingId,Meta meta,EpochSpec initialEpoch,
                          boolean logicalPartial,String reason) {
        public Context {
            Objects.requireNonNull(logicalMatchId);Objects.requireNonNull(recordingId);Objects.requireNonNull(meta);Objects.requireNonNull(initialEpoch);
            reason=bounded(reason);
        }
    }
    public record ClosedSegment(Context context,CaptureResult captureResult,long startUs,long endUs,long firstSeq,
                                long lastSeq,boolean logicalPartial,String reason) {
        public ClosedSegment { Objects.requireNonNull(context);Objects.requireNonNull(captureResult);reason=bounded(reason); }
    }
    public record Diagnostics(boolean active,boolean busy,CaptureStatus status,boolean tickOpen,long clientTickSeq,
                              long firstSeq,long lastSeq,int matchBoundaries,long managedUsedBytes,long managedPeakBytes,
                              CaptureTelemetry capture,String error) { }
    private record Closure(Context context,long startUs,long endUs,long firstSeq,long lastSeq,boolean partial,String reason) { }
    /** Client-only wrapper captures the actual initial epoch allocation without adding a second identity. */
    private static final class BootstrapTimeline implements EventTimeline {
        private final EventTimeline delegate;private TimelineStamp first;
        BootstrapTimeline(EventTimeline delegate){this.delegate=delegate;}
        public long timeUs(){return delegate.timeUs();}
        public long lastAllocatedEventSeq(){return delegate.lastAllocatedEventSeq();}
        public TimelineStamp next(long tick){TimelineStamp stamp=delegate.next(tick);if(first==null)first=stamp;return stamp;}
    }
    private final Thread owner=Thread.currentThread();
    private final Path tempRoot;private final DriverFactory driverFactory;private final FrameSink.Factory frameFactory;private final ByteBudget suppliedBudget;
    private CaptureCoordinator capture;private Driver driver;private EventTimeline activeTimeline;private ByteBudget sessionBudget;
    private Context context;private CompletableFuture<ClosedSegment> completion,sealing;private ClosedSegment lastClosed;
    private CaptureStatus lastStatus=CaptureStatus.OFF;private CaptureTelemetry lastTelemetry=CaptureTelemetry.DISABLED;
    private long startUs,firstSeq,lastSeq,lastTimeUs,lastEpoch,tick=-1;private int matchBoundaries;
    private boolean tickOpen,sampled,driverClosed,logicalPartial;private String error="";

    public ReplayRecordingController(Path tempRoot,DriverFactory driverFactory){this(tempRoot,driverFactory,FrameSink.JOURNAL,null);}
    public ReplayRecordingController(Path tempRoot,DriverFactory driverFactory,FrameSink.Factory frameFactory){this(tempRoot,driverFactory,frameFactory,null);}
    public ReplayRecordingController(Path tempRoot,DriverFactory driverFactory,FrameSink.Factory frameFactory,ByteBudget sharedBudget){
        this.tempRoot=Objects.requireNonNull(tempRoot).toAbsolutePath().normalize();this.driverFactory=Objects.requireNonNull(driverFactory);
        this.frameFactory=withManagedDirectory(this.tempRoot,Objects.requireNonNull(frameFactory));suppliedBudget=sharedBudget;
    }
    private static FrameSink.Factory withManagedDirectory(Path root,FrameSink.Factory delegate){
        return (request,settings,budget)->{prepareDirectory(root);return delegate.open(request,settings,budget);};
    }
    /** Worker-only, component-wise creation. Reject existing links/files before following any later component. */
    private static void prepareDirectory(Path absolute)throws IOException{
        Path current=absolute.getRoot();if(current==null)throw new IOException("Managed root must be absolute");
        verifyDirectory(current);
        for(Path component:absolute){
            verifyDirectory(current);current=current.resolve(component);
            try{Files.createDirectory(current);}catch(FileAlreadyExistsException existing){/* Verify without following it below. */}
            verifyDirectory(current);
        }
    }
    private static void verifyDirectory(Path path)throws IOException{
        BasicFileAttributes attributes=Files.readAttributes(path,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
        if(!attributes.isDirectory()||attributes.isSymbolicLink()||attributes.isOther()
                ||!path.toRealPath().equals(path.toRealPath(LinkOption.NOFOLLOW_LINKS)))throw new IOException("Unsafe managed directory: "+path.getFileName());
    }
    private void owner(){if(Thread.currentThread()!=owner)throw new IllegalStateException("Recorder controller outside client owner");}
    private static String bounded(String value){return value==null?"":value.substring(0,Math.min(512,value.length()));}

    public boolean start(Context next,EventTimeline timeline,CaptureSettings settings,long clientTickSeq,List<TimedEvent> prelude,Set<UUID> participants){
        owner();poll();if(capture!=null)return false;
        Objects.requireNonNull(next);Objects.requireNonNull(timeline);Objects.requireNonNull(settings);Objects.requireNonNull(prelude);Objects.requireNonNull(participants);
        if(clientTickSeq<0||prelude.size()>64||participants.size()>16)throw new IllegalArgumentException("Recorder startup admission cap");
        Set<UUID> immutableParticipants=Set.copyOf(participants);List<TimedEvent> immutablePrelude=List.copyOf(prelude);
        context=next;activeTimeline=timeline;logicalPartial=next.logicalPartial();error="";driverClosed=false;tickOpen=false;sampled=false;tick=clientTickSeq;
        startUs=0;firstSeq=lastSeq=lastTimeUs=lastEpoch=0;matchBoundaries=0;lastClosed=null;completion=new CompletableFuture<>();sealing=null;
        sessionBudget=suppliedBudget==null?new ByteBudget(settings.storageLimits().managedBytes()):suppliedBudget;
        BootstrapTimeline bootstrap=new BootstrapTimeline(timeline);
        capture=new CaptureCoordinator(settings,System::nanoTime,frameFactory,sessionBudget,bootstrap);
        Path target=tempRoot.resolve(next.recordingId()+".eprj");
        try{
            capture.start(new StartRequest(target,new Header(next.recordingId(),System.currentTimeMillis(),774,1),next.meta(),next.initialEpoch()),immutablePrelude,clientTickSeq);
            if(!immutablePrelude.isEmpty()){
                Stamp first=immutablePrelude.getFirst().stamp();startUs=first.timeUs();firstSeq=first.eventSeq();matchBoundaries=immutablePrelude.size();
            }else if(bootstrap.first!=null){startUs=bootstrap.first.timeUs();firstSeq=bootstrap.first.eventSeq();}
            snapshotAccepted();
            if(capture.active()){
                driver=Objects.requireNonNull(driverFactory.create(capture,settings,immutableParticipants),"Driver factory returned null");
                capture.beginTick(clientTickSeq);tickOpen=true;
                try{capture.runCaptureWork(()->{driver.setParticipants(immutableParticipants);driver.start();});snapshotAccepted();}
                finally{if(capture.active())capture.endTick();tickOpen=false;sampled=true;snapshotAccepted();}
            }
        }catch(RuntimeException failure){abort("DRIVER_START_FAILED",failure);}
        poll();return capture!=null&&sealing==null&&capture.active();
    }

    /** Eager bootstrap already consumed startup tick; repeated begin never resets its quotas. */
    public void beginTick(long clientTickSeq){
        owner();poll();if(!isCapturing())return;
        if(clientTickSeq<tick)throw new IllegalArgumentException("Recorder tick moved backwards");
        if(clientTickSeq==tick)return;
        if(tickOpen){abort("TICK_BRACKET",new IllegalStateException("Previous recorder tick is still open"));poll();return;}
        snapshotAccepted();tick=clientTickSeq;sampled=false;capture.beginTick(clientTickSeq);tickOpen=capture.active();poll();
    }
    public void sample(){
        owner();poll();if(!isCapturing()||!tickOpen||sampled)return;sampled=true;snapshotAccepted();
        try{capture.runCaptureWork(driver::tick);}catch(RuntimeException failure){abort("DRIVER_TICK_FAILED",failure);}
        snapshotAccepted();poll();
    }
    public void endTick(){
        owner();poll();if(!isCapturing()||!tickOpen)return;snapshotAccepted();
        try{capture.endTick();}catch(RuntimeException failure){abort("CAPTURE_TICK_FAILED",failure);}
        tickOpen=false;snapshotAccepted();poll();
    }
    public boolean emitStamped(TimelineStamp stamp,Event event){
        owner();poll();if(!isCapturing())return false;snapshotAccepted();boolean accepted=capture.emitStamped(stamp,event);
        if(accepted&&event instanceof MatchRoundEvent)matchBoundaries++;snapshotAccepted();poll();return accepted;
    }
    public Optional<TrackRef> capturedTrack(UUID uuid){
        owner();poll();if(!isCapturing()||driver==null)return Optional.empty();
        try{return Objects.requireNonNull(driver.capturedTrack(Objects.requireNonNull(uuid)));}
        catch(RuntimeException failure){abort("DRIVER_TRACK_FAILED",failure);poll();return Optional.empty();}
    }
    public void setParticipants(Set<UUID> participants){
        owner();Objects.requireNonNull(participants);if(participants.size()>16)throw new IllegalArgumentException("Participant cap16");
        poll();if(!isCapturing())return;Set<UUID> immutable=Set.copyOf(participants);snapshotAccepted();
        try{capture.runCaptureWork(()->driver.setParticipants(immutable));}catch(RuntimeException failure){abort("DRIVER_PARTICIPANTS_FAILED",failure);}
        snapshotAccepted();poll();
    }
    public long contextEpochId(){owner();poll();snapshotAccepted();return isCapturing()?lastEpoch:0;}
    public boolean active(){owner();poll();return isCapturing();}
    public boolean busy(){owner();poll();return capture!=null;}
    public CaptureStatus status(){owner();poll();return capture==null?lastStatus:capture.status();}
    public ByteBudget sharedBudget(){owner();return sessionBudget==null?suppliedBudget:sessionBudget;}
    private boolean isCapturing(){return capture!=null&&sealing==null&&capture.active();}

    /** Nonblocking; logical partial coverage is independent of a physically valid READY file. */
    public CompletableFuture<ClosedSegment> finish(Reason reason,long endUs,long lastSourceSeq,boolean partial,String detail){
        owner();Objects.requireNonNull(reason);if(endUs<0||lastSourceSeq<0)throw new IllegalArgumentException("Negative segment end");
        poll();if(sealing!=null)return completion;
        if(capture==null)return completion==null?CompletableFuture.completedFuture(lastClosed):completion;
        return seal(reason,endUs,partial,detail);
    }
    private CompletableFuture<ClosedSegment> seal(Reason reason,long endUs,boolean partial,String detail){
        snapshotAccepted();logicalPartial|=partial;if(capture.active())capture.prepareFinish();snapshotAccepted();closeDriver();snapshotAccepted();tickOpen=false;
        Closure metadata=new Closure(context,startUs,Math.max(Math.max(startUs,endUs),lastTimeUs),firstSeq,lastSeq,
                logicalPartial||!error.isBlank(),bounded(detail));
        CompletableFuture<CaptureResult> writing=capture.finish(reason);
        // The worker continuation captures immutable metadata only, never this/driver/timeline/client state.
        sealing=writing.thenApply(result->closed(metadata,result));
        CompletableFuture<ClosedSegment> published=completion;
        sealing.whenComplete((result,failure)->{if(failure==null)published.complete(result);else published.completeExceptionally(failure);});
        return completion;
    }
    private static ClosedSegment closed(Closure metadata,CaptureResult result){
        boolean partial=metadata.partial()||result.status()!=CaptureStatus.READY;
        String reason=metadata.reason().isBlank()?metadata.context().reason():metadata.reason();
        if(result.status()!=CaptureStatus.READY)reason=bounded(reason+"; "+result.reason());
        return new ClosedSegment(metadata.context(),result,metadata.startUs(),metadata.endUs(),metadata.firstSeq(),metadata.lastSeq(),partial,reason);
    }
    private void snapshotAccepted(){
        if(capture==null)return;CaptureContext observed=capture.lastAcceptedContext();
        if(observed.eventSeq()>0){lastSeq=Math.max(lastSeq,observed.eventSeq());lastTimeUs=Math.max(lastTimeUs,observed.timeUs());lastEpoch=observed.epochId();}
    }
    private void closeDriver(){
        if(driver==null||driverClosed)return;driverClosed=true;Driver closing=driver;driver=null;
        try{closing.close();}catch(RuntimeException failure){error=bounded("DRIVER_CLOSE_FAILED: "+failure);logicalPartial=true;if(capture!=null)capture.fail(Reason.UNSPECIFIED,error);}
    }
    private void abort(String reason,RuntimeException failure){
        error=bounded(reason+": "+failure);logicalPartial=true;if(capture!=null)capture.fail(Reason.UNSPECIFIED,error);
    }
    public void poll(){
        owner();if(capture==null)return;
        if(sealing==null&&!capture.active()){
            CaptureStatus failed=capture.status();logicalPartial=true;
            String detail=error.isBlank()?capture.telemetry().failureReason():error;
            long now=lastTimeUs;try{if(activeTimeline!=null)now=Math.max(now,activeTimeline.timeUs());}catch(RuntimeException failure){detail=bounded(detail+"; TIMELINE: "+failure);}
            seal(failed==CaptureStatus.IO_FAILED?Reason.IO_FAILED:Reason.UNSPECIFIED,now,true,detail);
        }
        if(sealing!=null&&sealing.isDone()){
            try{lastClosed=sealing.getNow(null);lastStatus=lastClosed.captureResult().status();lastTelemetry=lastClosed.captureResult().telemetry();}
            catch(CompletionException failure){lastStatus=CaptureStatus.INCOMPLETE;error=bounded("SEGMENT_COMPLETION_FAILED: "+failure);}
            closeDriver();capture=null;activeTimeline=null;sessionBudget=null;tickOpen=false;
        }
    }
    public void reap(){poll();}
    public CompletableFuture<ClosedSegment> completion(){owner();poll();return completion==null?CompletableFuture.completedFuture(lastClosed):completion;}
    public Optional<ClosedSegment> lastClosed(){owner();poll();return Optional.ofNullable(lastClosed);}
    public Diagnostics diagnostics(){
        owner();poll();CaptureTelemetry telemetry=capture==null?lastTelemetry:capture.telemetry();ByteBudget budget=sessionBudget==null?suppliedBudget:sessionBudget;
        return new Diagnostics(isCapturing(),capture!=null,capture==null?lastStatus:capture.status(),tickOpen,tick,firstSeq,lastSeq,matchBoundaries,
                budget==null?0:budget.used(),budget==null?telemetry.managedPeakBytes():budget.peak(),telemetry,error);
    }
    @Override public void close(){owner();if(capture!=null){long now=lastTimeUs;try{if(activeTimeline!=null)now=Math.max(now,activeTimeline.timeUs());}catch(RuntimeException ignored){logicalPartial=true;}finish(Reason.MODULE_DISABLED,now,lastSeq,true,"Controller closed");}}
}
