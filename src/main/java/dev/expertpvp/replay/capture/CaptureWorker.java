package dev.expertpvp.replay.capture;

import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.playback.*;
import dev.expertpvp.replay.storage.*;
import java.io.*;
import java.nio.file.Path;
import java.util.*;
import static dev.expertpvp.replay.capture.CaptureCommands.*;

/** Worker sees immutable commands only. There is deliberately no producer, SectionSource or game adapter field. */
final class CaptureWorker implements Runnable {
    private record OwnedPage(SectionPage page,ByteBudget.Reservation admission){ }
    private final StartRequest request;private final CaptureSettings settings;private final FrameSink.Factory factory;
    private final ByteBudget budget;private final Mailbox mailbox;private final Control control;
    private final Map<Long,OwnedPage> pages=new LinkedHashMap<>();
    private final List<TimedEvent> buffered=new ArrayList<>();private final List<Envelope> bufferedOwnership=new ArrayList<>();
    private FrameType bufferedType;private FrameSink sink;private SceneMaterializer model;private ByteBudget.Reservation sceneEnvelope;
    private long frameSeq,pageSeq,lastCheckpointUs=-1,lastTime;private Stamp cursor;
    CaptureWorker(StartRequest request,CaptureSettings settings,FrameSink.Factory factory,ByteBudget budget,Mailbox mailbox,Control control){
        this.request=request;this.settings=settings;this.factory=factory;this.budget=budget;this.mailbox=mailbox;this.control=control;
    }
    public void run(){
        CaptureStatus resultStatus=CaptureStatus.INCOMPLETE;String detail="Capture stopped before writer startup";Path journal=null,part=null,manifest=null;
        try{
            sceneEnvelope=budget.reserve(32L*1024*1024);
            model=new SceneMaterializer(id->{OwnedPage page=pages.get(id);if(page==null)throw new IllegalArgumentException("Missing capture page "+id);return page.page();});
            sink=factory.open(request,settings,budget);part=sink.partPath();manifest=sink.manifestPath();
            append(FrameType.META,request.meta(),0);
            synchronized(control){if(control.accepting)control.status=CaptureStatus.CAPTURING;}
            control.started.complete(null);
            Envelope next;
            while((next=mailbox.take(control))!=null)process(next);
            flush();Terminal stop=control.terminal.get();
            if(stop==null)throw new IOException("Capture mailbox ended without a terminal state");
            if(stop.complete()){
                checkpoint(stop.stamp(),true);
                var committed=sink.commit(stop.reason());journal=committed.journal();manifest=committed.manifest();resultStatus=CaptureStatus.READY;detail="Committed observed capture; partial/unknown coverage remains explicitly encoded";
            }else{
                // The client allocated this distinct identity before shutdown. Workers never allocate or reuse IDs.
                Stamp gapStamp=stop.stamp();
                if(gapStamp!=null){
                    if(cursor!=null&&(gapStamp.eventSeq()<=cursor.eventSeq()||gapStamp.timeUs()<lastTime))throw new IOException("Invalid client GAP cursor");
                    GapEvent gap=new GapEvent(GapScope.ALL,null,null,null,stop.missingStartUs(),null,stop.firstMissingSeq(),null,stop.reason(),Quality.PARTIAL);
                    apply(new TimedEvent(gapStamp,gap),null);flush();if(model.snapshot().epoch()!=null)checkpoint(gapStamp,true);
                }
                resultStatus=CaptureStatus.INCOMPLETE;detail=stop.detail();
            }
        }catch(Throwable failure){
            detail=failure.getClass().getSimpleName()+": "+failure.getMessage();
            resultStatus=failure instanceof EprjException ex&&ex.code().equals("FILE_LIMIT")?CaptureStatus.QUOTA_REACHED:failure instanceof IOException?CaptureStatus.IO_FAILED:CaptureStatus.INCOMPLETE;
            control.failed(resultStatus,detail);control.started.completeExceptionally(failure);
            // Never publish READY after a failed command/codec/disk operation. The last whole prefix remains recoverable.
        }finally{
            closeBufferedOwnership();mailbox.closeAndDiscard();
            if(sink!=null)try{sink.close();}catch(IOException failure){resultStatus=CaptureStatus.IO_FAILED;detail+="; close: "+failure;}
            for(OwnedPage page:pages.values())page.admission().close();pages.clear();model=null;
            if(sceneEnvelope!=null)sceneEnvelope.close();
            control.workerFinished(resultStatus,journal,part,manifest,detail);
        }
    }
    private void process(Envelope entry)throws IOException{
        boolean transferred=false;
        try{
            Command command=entry.command;
            if(command instanceof Definition definition){flush();append(definition.type(),definition.payload(),definition.timeUs());}
            else if(command instanceof Open open){flush();SectionPage page=admit(emptyPage());writePageIfNew(page,open.stamp().timeUs());
                SectionState state=new SectionState(open.section().epochId(),open.section().pos(),open.section().incarnationId(),page.pageId(),open.stamp().timeUs(),open.stamp().eventSeq(),open.stamp().timeUs(),null,Coverage.UNKNOWN,Reason.UNSPECIFIED,
                    Fidelity.PARTIAL_COVERAGE.bit()|CaptureAux.UNKNOWN.fidelityMask());
                apply(new TimedEvent(open.stamp(),state),entry);transferred=true;trimPages();}
            else if(command instanceof Frozen frozen){flush();SectionPage page=admit(pack(frozen.section()));writePageIfNew(page,frozen.stamp().timeUs());
                boolean full=page.knownMode()==KnownMaskMode.FULL;long fidelity=frozen.section().aux.fidelityMask()|(full?0:Fidelity.PARTIAL_COVERAGE.bit());
                SectionRef ref=frozen.section().ref;SectionState state=new SectionState(ref.epochId(),ref.pos(),ref.incarnationId(),page.pageId(),frozen.stamp().timeUs(),frozen.stamp().eventSeq(),frozen.stamp().timeUs(),null,full?Coverage.KNOWN:Coverage.UNKNOWN,Reason.UNSPECIFIED,fidelity);
                apply(new TimedEvent(frozen.stamp(),state),entry);transferred=true;trimPages();}
            else if(command instanceof Auxiliary auxiliary){flush();SceneSnapshot.Section old=model.snapshot().sections().get(auxiliary.section().pos());
                if(old==null||!old.assignment().ref().equals(auxiliary.section()))throw new IllegalArgumentException("Auxiliary update refers to an expired section");
                SectionPage packed=SceneMaterializer.packPage(old,nextPageId());CaptureAux aux=auxiliary.aux();
                SectionPage page=admit(EprjWire.pageWithDigest(new SectionPage(packed.pageId(),packed.palette(),packed.bits(),packed.packed(),packed.knownMode(),packed.knownMask(),aux.blockLight(),aux.skyLight(),aux.biome(),aux.attachments(),Bytes.EMPTY)));
                writePageIfNew(page,auxiliary.stamp().timeUs());SectionState s=old.assignment();
                long auxBits=Fidelity.MISSING_BLOCK_LIGHT.bit()|Fidelity.MISSING_SKY_LIGHT.bit()|Fidelity.MISSING_BIOME.bit()|Fidelity.UNSUPPORTED_BLOCK_ENTITY_VISUAL.bit();
                long fidelity=(s.fidelityMask()&~auxBits)|aux.fidelityMask();
                SectionState state=new SectionState(s.epochId(),s.pos(),s.incarnationId(),page.pageId(),auxiliary.stamp().timeUs(),auxiliary.stamp().eventSeq(),s.coverageStart(),s.coverageEnd(),s.coverage(),s.reason(),fidelity);
                apply(new TimedEvent(auxiliary.stamp(),state),entry);transferred=true;trimPages();}
            else if(command instanceof Data data){
                if(data.event().event() instanceof EpochBegin){flush();if(cursor!=null)checkpoint(new Stamp(data.event().stamp().timeUs(),cursor.eventSeq(),data.event().stamp().clientTickSeq()),true);}
                apply(data.event(),entry);transferred=true;
                if(data.event().event() instanceof EpochBegin||data.event().event() instanceof MatchRoundEvent){flush();checkpoint(data.event().stamp(),true);trimPages();}
                else if(data.event().event() instanceof SectionUnload){trimPages();}
            }
            else if(command instanceof Pulse pulse){flush();checkpoint(pulse.stamp(),false);}
            else throw new IllegalArgumentException("Unknown immutable capture command");
        }finally{if(!transferred)entry.close();}
    }
    private void apply(TimedEvent event,Envelope ownership)throws IOException{
        FrameType type=eventType(event.event());if(bufferedType!=null&&(bufferedType!=type||buffered.size()>=128))flush();
        model.accept(event);cursor=event.stamp();lastTime=Math.max(lastTime,cursor.timeUs());bufferedType=type;buffered.add(event);if(ownership!=null)bufferedOwnership.add(ownership);
    }
    private static FrameType eventType(Event event){
        if(event instanceof EpochBegin)return FrameType.EPOCH_BEGIN;if(event instanceof SectionState)return FrameType.SECTION_STATE;if(event instanceof BlockChange)return FrameType.BLOCK_EVENTS;if(event instanceof SectionUnload)return FrameType.SECTION_UNLOAD;
        if(event instanceof EntitySpawn||event instanceof EntitySample||event instanceof EntityAppearance||event instanceof EntityAnimation||event instanceof EntityTeleport||event instanceof EntityDespawn)return FrameType.ENTITY_EVENTS;
        if(event instanceof CombatEvent)return FrameType.COMBAT_EVENTS;if(event instanceof VisualEvent)return FrameType.VISUAL_EVENTS;if(event instanceof MatchRoundEvent)return FrameType.MATCH_ROUND_EVENTS;if(event instanceof UserMarker)return FrameType.USER_MARKERS;if(event instanceof GapEvent)return FrameType.GAP;
        throw new IllegalArgumentException("Unsupported capture event type");
    }
    private void flush()throws IOException{
        if(buffered.isEmpty())return;
        try{append(bufferedType,new EventBatch(bufferedType,List.copyOf(buffered)),buffered.getFirst().stamp().timeUs());}
        finally{buffered.clear();bufferedType=null;closeBufferedOwnership();}
    }
    private void closeBufferedOwnership(){for(Envelope entry:bufferedOwnership)entry.close();bufferedOwnership.clear();}
    private void append(FrameType type,Payload payload,long timeUs)throws IOException{
        sink.append(new Frame(frameSeq,timeUs,type,EprjWire.requires(type),payload));frameSeq++;control.workerFrames=frameSeq;lastTime=Math.max(lastTime,timeUs);
    }
    private long lastEmittedPage;
    private void writePageIfNew(SectionPage page,long time)throws IOException{if(page.pageId()>lastEmittedPage){append(FrameType.SECTION_PAGE,new SectionPages(List.of(page)),time);lastEmittedPage=page.pageId();}}
    private long nextPageId(){return pageSeq=Math.addExact(pageSeq,1);}
    private SectionPage emptyPage()throws EprjException{return EprjWire.pageWithDigest(new SectionPage(nextPageId(),List.of(),0,Bytes.EMPTY,KnownMaskMode.EMPTY,Bytes.EMPTY,Bytes.EMPTY,Bytes.EMPTY,null,List.of(),Bytes.EMPTY));}
    private SectionPage pack(FrozenSection frozen)throws EprjException{
        int[] ids=new int[4096];for(int i=0;i<4096;i++)ids[i]=frozen.state(i);
        SectionPage template=new SectionPage(1,List.of(),0,Bytes.EMPTY,KnownMaskMode.EMPTY,Bytes.EMPTY,frozen.aux.blockLight(),frozen.aux.skyLight(),frozen.aux.biome(),frozen.aux.attachments(),Bytes.EMPTY);
        SectionState assignment=new SectionState(frozen.ref.epochId(),frozen.ref.pos(),frozen.ref.incarnationId(),1,0,0,0,null,Coverage.UNKNOWN,Reason.UNSPECIFIED,0);
        var section=new SceneSnapshot.Section(assignment,template,SectionCells.copyOf(ids),true);
        return EprjWire.pageWithDigest(SceneMaterializer.packPage(section,nextPageId()));
    }
    private SectionPage admit(SectionPage candidate)throws EprjException{
        for(OwnedPage current:pages.values())if(sameContent(candidate,current.page()))return current.page();
        long bytes=512+candidate.palette().size()*24L+candidate.packed().size()*2L+candidate.knownMask().size()*2L+candidate.blockLight().size()*2L+candidate.skyLight().size()*2L;
        if(candidate.biome()!=null){bytes+=candidate.biome().packed().size()*2L;for(String key:candidate.biome().palette())bytes+=CaptureCost.string(key);}
        for(VisualAttachment attachment:candidate.attachments())bytes+=CaptureCost.visual(attachment);
        ByteBudget.Reservation admission=budget.reserve(bytes);pages.put(candidate.pageId(),new OwnedPage(candidate,admission));return candidate;
    }
    private static boolean sameContent(SectionPage a,SectionPage b){return a.digest().equals(b.digest())&&a.palette().equals(b.palette())&&a.bits()==b.bits()&&a.packed().equals(b.packed())&&a.knownMode()==b.knownMode()&&a.knownMask().equals(b.knownMask())&&a.blockLight().equals(b.blockLight())&&a.skyLight().equals(b.skyLight())&&Objects.equals(a.biome(),b.biome())&&a.attachments().equals(b.attachments());}
    private void checkpoint(Stamp requested,boolean force)throws IOException{
        if(cursor==null||model.snapshot().epoch()==null)return;long time=Math.max(lastTime,requested.timeUs());
        if(!force&&lastCheckpointUs>=0&&time-lastCheckpointUs<settings.checkpointIntervalUs())return;
        flush();var exported=model.exportCheckpoint(section->{try{return admit(EprjWire.pageWithDigest(SceneMaterializer.packPage(section,nextPageId())));}catch(EprjException ex){throw new UncheckedIOException(ex);}});
        for(SectionPage page:exported.materializedPages())writePageIfNew(page,time);
        Checkpoint old=exported.checkpoint();Stamp stamp=new Stamp(time,cursor.eventSeq(),Math.max(cursor.clientTickSeq(),requested.clientTickSeq()));
        Checkpoint checkpoint=new Checkpoint(stamp,old.currentEpoch(),old.roundId(),old.sections(),old.entities(),old.activeBoundaries(),old.activeVisuals(),old.gaps());
        append(FrameType.CHECKPOINT,checkpoint,time);model.restore(checkpoint);cursor=stamp;lastCheckpointUs=time;control.checkpoints++;trimPages();
    }
    private void trimPages(){
        Set<Long> live=new HashSet<>();for(var section:model.snapshot().sections().values())live.add(section.sourcePage().pageId());
        var iterator=pages.entrySet().iterator();while(iterator.hasNext()){var entry=iterator.next();if(!live.contains(entry.getKey())){entry.getValue().admission().close();iterator.remove();}}
    }
}
