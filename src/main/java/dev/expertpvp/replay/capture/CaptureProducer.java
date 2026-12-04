package dev.expertpvp.replay.capture;

import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.storage.*;
import dev.expertpvp.timeline.EventTimeline;
import dev.expertpvp.timeline.TimelineStamp;
import java.util.*;
import java.util.function.LongSupplier;
import static dev.expertpvp.replay.capture.CaptureCommands.*;

/** All live references stay here on the owner thread. The worker is never given this object. */
final class CaptureProducer implements AutoCloseable {
    private static final class Slot implements AutoCloseable {
        final SectionRef ref;final SectionSource source;final ByteBudget.Reservation admission;
        BaselineBuilder builder;boolean auxDirty;
        Slot(SectionRef ref,SectionSource source,ByteBudget.Reservation admission,ByteBudget budget,Thread owner){this.ref=ref;this.source=source;this.admission=admission;builder=new BaselineBuilder(ref,source,budget,owner);}
        public void close(){if(builder!=null){builder.close();builder=null;}admission.close();}
    }
    private final CaptureSettings settings;private final Thread owner;private final LongSupplier clock;private final long began;private final EventTimeline timeline;
    private final ByteBudget budget;private final Mailbox mailbox;final Control control;
    private final ByteBudget.Reservation envelope;private final CaptureDictionary dictionary;
    private final Map<SectionPos,Slot> slots=new LinkedHashMap<>();private final Slot[] iteration;
    private SectionRef resumeBaseline;
    private long epochId,eventSeq,tickSeq,incarnation,trackId,lastUs,submittedTimeUs,workNanos,workStart;private int tickEvents,roundRobin,workDepth;
    private EpochSpec epoch;private boolean closed,tickOpen,everTick;
    CaptureProducer(CaptureSettings settings,Thread owner,LongSupplier clock,ByteBudget budget,Mailbox mailbox,Control control,EventTimeline timeline)throws EprjException{
        this.settings=settings;this.owner=owner;this.clock=clock;this.budget=budget;this.mailbox=mailbox;this.control=control;this.timeline=timeline;began=clock.getAsLong();
        // Includes bounded platform registry/cache pointers, auxiliary copy scratch and iteration storage.
        envelope=budget.reserve(2L*1024*1024+512*1024);iteration=new Slot[settings.residentSections()];
        dictionary=new CaptureDictionary(budget,(type,payload,bytes)->offer(new Definition(type,payload,timeUs()),bytes,null));
    }
    void initialize(EpochSpec initial,List<TimedEvent> prelude,long initialTickSeq){
        try{
            for(TimedEvent event:prelude){Stamp s=event.stamp();if(!emitStamped(new TimelineStamp(s.timeUs(),s.eventSeq(),s.clientTickSeq()),event.event()))return;}
            tickSeq=Math.max(tickSeq,initialTickSeq);
            dictionary.block("minecraft:air",Map.of());if(control.accepting)changeEpoch(initial);
        }catch(Exception ex){abort(Reason.UNSPECIFIED,"CAPTURE_INITIALIZATION: "+ex,null);}
    }
    boolean owner(){return Thread.currentThread()==owner;}
    boolean active(){return !closed&&control.accepting;}
    private boolean usable(){if(!active())return false;if(!owner()){synchronized(control){control.foreign++;}return false;}return true;}
    private long timeUs(){long elapsed=timeline==null?(clock.getAsLong()-began)/1000:timeline.timeUs();lastUs=Math.max(lastUs,Math.max(0,elapsed));return lastUs;}
    CaptureContext context(){if(!usable()||epoch==null)return CaptureContext.DISABLED;return new CaptureContext(epochId,epoch.dimensionKey(),epoch.originX(),epoch.originY(),epoch.originZ(),timeUs(),eventSeq,tickSeq,epoch.roundId());}
    int blockState(String key,Map<String,String> properties){if(!usable())return 0;try{return dictionary.block(key,properties);}catch(Exception ex){abort(Reason.UNSPECIFIED,"BLOCK_DICTIONARY: "+ex,null);return 0;}}
    int entityType(String key,String adapter,int version,long caps){if(!usable())return 0;try{return dictionary.type(key,adapter,version,caps);}catch(Exception ex){abort(Reason.UNSPECIFIED,"TYPE_DICTIONARY: "+ex,null);return 0;}}
    int equipment(EquipmentDescriptor descriptor){if(!usable())return 0;try{return dictionary.equipment(descriptor);}catch(Exception ex){abort(Reason.UNSPECIFIED,"EQUIPMENT_DICTIONARY: "+ex,null);return 0;}}
    long nextTrackId(){if(!usable())return 0;try{return trackId=Math.addExact(trackId,1);}catch(ArithmeticException ex){abort(Reason.UNSPECIFIED,"TRACK_ID_LIMIT",null);return 0;}}
    private Stamp nextStamp(boolean required){
        if(!active())return null;
        if(tickEvents>=settings.eventChangesPerTick()){if(required)abort(Reason.EVENT_OVERFLOW,"EVENT_LIMIT: more than "+settings.eventChangesPerTick()+" captured changes in client tick "+tickSeq,null);return null;}
        try{Stamp stamp=allocateStamp();tickEvents++;return stamp;}catch(RuntimeException ex){abort(Reason.UNSPECIFIED,"EVENT_SEQUENCE_LIMIT",null);return null;}
    }
    private Stamp allocateStamp(){
        if(timeline==null)return new Stamp(timeUs(),eventSeq=Math.addExact(eventSeq,1),tickSeq);
        TimelineStamp allocated=timeline.next(tickSeq);
        if(allocated.eventSeq()<=eventSeq||allocated.timeUs()<submittedTimeUs)throw new IllegalStateException("Shared timeline moved backwards");
        eventSeq=allocated.eventSeq();lastUs=Math.max(lastUs,allocated.timeUs());return new Stamp(allocated.timeUs(),allocated.eventSeq(),allocated.clientTickSeq());
    }
    private boolean offer(Command command,long bytes,Stamp failureStamp){
        if(!active())return false;
        try{if(mailbox.offer(command,Math.max(128,bytes))){
            long published=command instanceof Definition d?d.timeUs():command instanceof Open o?o.stamp().timeUs():command instanceof Frozen f?f.stamp().timeUs():command instanceof Auxiliary a?a.stamp().timeUs():command instanceof Data d?d.event().stamp().timeUs():command instanceof Pulse p?p.stamp().timeUs():0;
            submittedTimeUs=Math.max(submittedTimeUs,published);return true;
        }abort(Reason.QUEUE_OVERFLOW,"QUEUE_LIMIT: bounded writer mailbox is full",failureStamp);}
        catch(EprjException ex){abort(Reason.UNSPECIFIED,"MANAGED_BUDGET: "+ex.getMessage(),failureStamp);}return false;
    }
    private void accepted(Stamp stamp){control.events++;control.lastAcceptedStamp=stamp;control.lastAcceptedEpoch=epoch;control.lastAcceptedEpochId=epochId;}
    SectionRef acquire(SectionPos position,SectionSource source){
        if(!usable())return null;Slot old=slots.get(position);if(old!=null)return old.ref;
        if(slots.size()>=settings.residentSections()){abort(Reason.UNSPECIFIED,"RESIDENT_SECTION_LIMIT",null);return null;}
        try{
            Objects.requireNonNull(position);Objects.requireNonNull(source);Stamp stamp=nextStamp(true);if(stamp==null)return null;
            long next=Math.addExact(incarnation,1);var admission=budget.reserve(256);SectionRef ref=new SectionRef(epochId,position,next);Slot slot=new Slot(ref,source,admission,budget,owner);incarnation=next;
            if(!offer(new Open(ref,stamp),512,stamp)){slot.close();return null;}slots.put(position,slot);accepted(stamp);return ref;
        }catch(Exception ex){abort(Reason.UNSPECIFIED,"SECTION_ADMISSION: "+ex,null);return null;}
    }
    private Slot slot(SectionRef reference){Slot slot=reference==null?null:slots.get(reference.pos());return slot!=null&&slot.ref.equals(reference)?slot:null;}
    void unload(SectionRef reference,Reason reason){
        if(!usable())return;Slot slot=slot(reference);if(slot==null)return;
        Stamp stamp=nextStamp(true);if(stamp==null)return;
        if(offer(new Data(new TimedEvent(stamp,new SectionUnload(reference.epochId(),reference.pos(),reference.incarnationId(),reason))),1024,stamp))accepted(stamp);
        if(reference.equals(resumeBaseline)){
            // Removal shifts insertion-order indices: continue at its successor, not a replacement appended later.
            int successor=0;for(Slot present:slots.values()){if(present==slot)break;successor++;}
            roundRobin=successor;resumeBaseline=null;
        }
        slots.remove(reference.pos());slot.close();
    }
    SectionRef replace(SectionPos position,SectionSource source){
        if(!usable())return null;Slot previous=slots.get(position);if(previous!=null)unload(previous.ref,Reason.CHUNK_REPLACE);
        if(!active())return null;control.replacements++;return acquire(position,source);
    }
    void auxChanged(SectionRef reference){if(!usable())return;Slot slot=slot(reference);if(slot!=null)slot.auxDirty=true;}
    boolean blockCommit(SectionRef reference,int index,int before,int after,Provenance provenance){
        if(!usable())return false;Slot slot=slot(reference);if(slot==null)return false;
        if(before==after){control.noops++;return false;}
        if(index<0||index>=4096||before<0||before>65535||after<1||after>65535||provenance==null){abort(Reason.UNSPECIFIED,"INVALID_BLOCK_COMMIT",null);return false;}
        Stamp stamp=nextStamp(true);if(stamp==null)return false;
        if(slot.builder!=null)slot.builder.normalize(index,after);
        var event=new BlockChange(reference.epochId(),reference.pos(),reference.incarnationId(),index,before,after,provenance,null);
        if(!offer(new Data(new TimedEvent(stamp,event)),1024,stamp))return false;accepted(stamp);control.blocks++;return true;
    }
    boolean emit(Event event){
        if(!usable())return false;
        if(!(event instanceof EntitySpawn||event instanceof EntitySample||event instanceof EntityAppearance||event instanceof EntityAnimation||event instanceof EntityTeleport
            ||event instanceof EntityDespawn||event instanceof CombatEvent||event instanceof VisualEvent||event instanceof MatchRoundEvent||event instanceof UserMarker||event instanceof GapEvent)){
            abort(Reason.UNSPECIFIED,"PLATFORM_EVENT_TYPE: use owned section/epoch API",null);return false;
        }
        Stamp stamp=nextStamp(true);if(stamp==null)return false;
        if(!offer(new Data(new TimedEvent(stamp,event)),CaptureCost.event(event),stamp))return false;
        if(event instanceof MatchRoundEvent round&&round.roundId()!=null&&epoch!=null)epoch=new EpochSpec(epoch.dimensionKey(),epoch.originX(),epoch.originY(),epoch.originZ(),epoch.reason(),round.roundId());
        accepted(stamp);return true;
    }
    boolean emitStamped(TimelineStamp source,Event event){
        if(!usable())return false;Objects.requireNonNull(source);Objects.requireNonNull(event);
        if(timeline==null||source.eventSeq()>timeline.lastAllocatedEventSeq()||source.eventSeq()<=eventSeq
                ||source.timeUs()<submittedTimeUs||source.clientTickSeq()<tickSeq||everTick&&source.clientTickSeq()!=tickSeq){
            abort(Reason.UNSPECIFIED,"SHARED_STAMP_ORDER: unallocated, duplicate or backward stamp",null);return false;
        }
        if(!(event instanceof EntitySpawn||event instanceof EntitySample||event instanceof EntityAppearance||event instanceof EntityAnimation||event instanceof EntityTeleport
                ||event instanceof EntityDespawn||event instanceof CombatEvent||event instanceof VisualEvent||event instanceof MatchRoundEvent||event instanceof UserMarker||event instanceof GapEvent)){
            abort(Reason.UNSPECIFIED,"PLATFORM_EVENT_TYPE: use owned section/epoch API",null);return false;
        }
        Stamp stamp=new Stamp(source.timeUs(),source.eventSeq(),source.clientTickSeq());
        if(tickEvents>=settings.eventChangesPerTick()){abort(Reason.EVENT_OVERFLOW,"EVENT_LIMIT: shared semantic event was not admitted",stamp);return false;}
        eventSeq=stamp.eventSeq();tickSeq=stamp.clientTickSeq();lastUs=Math.max(lastUs,stamp.timeUs());tickEvents++;
        if(!offer(new Data(new TimedEvent(stamp,event)),CaptureCost.event(event),stamp))return false;
        if(event instanceof MatchRoundEvent round&&round.roundId()!=null&&epoch!=null)epoch=new EpochSpec(epoch.dimensionKey(),epoch.originX(),epoch.originY(),epoch.originZ(),epoch.reason(),round.roundId());accepted(stamp);return true;
    }
    boolean worldChanged(String dimension,long x,long y,long z,Reason reason){if(!usable())return false;try{changeEpoch(new EpochSpec(dimension,x,y,z,reason,epoch==null?null:epoch.roundId()));return active();}catch(Exception ex){abort(Reason.UNSPECIFIED,"EPOCH_CHANGE: "+ex,null);return false;}}
    private void changeEpoch(EpochSpec next){
        CaptureDictionary.resource(next.dimensionKey());Objects.requireNonNull(next.reason());
        clearSlots();long id=Math.addExact(epochId,1);Stamp stamp=nextStamp(true);if(stamp==null)return;
        epochId=id;epoch=next;EpochBegin begin=new EpochBegin(id,next.dimensionKey(),next.originX(),next.originY(),next.originZ(),next.reason(),next.roundId());
        if(offer(new Data(new TimedEvent(stamp,begin)),1024,stamp))accepted(stamp);
    }
    void beginTick(long sequence){
        if(!usable())return;
        if(tickOpen||sequence<tickSeq||everTick&&sequence<=tickSeq){abort(Reason.UNSPECIFIED,"CLIENT_TICK_BRACKET: nested or repeated tick sequence",null);return;}
        if(everTick||sequence!=tickSeq){tickEvents=0;workNanos=0;}
        tickSeq=sequence;control.cellsLast=0;tickOpen=true;everTick=true;
    }
    private void beginWork(){if(workDepth++==0)workStart=clock.getAsLong();}
    private void endWork(){if(--workDepth==0)workNanos+=Math.max(0,clock.getAsLong()-workStart);}
    private long elapsedWork(){return workNanos+(workDepth==0?0:Math.max(0,clock.getAsLong()-workStart));}
    private boolean timeAvailable(){return elapsedWork()<settings.cooperativeNanos();}
    long cooperativeRemaining(){return usable()?Math.max(0,settings.cooperativeNanos()-elapsedWork()):0;}
    void runWork(Runnable action){if(!usable())return;beginWork();try{action.run();}catch(RuntimeException failure){abort(Reason.UNSPECIFIED,"PLATFORM_CAPTURE_WORK: "+failure,null);}finally{endWork();}}
    void endTick(){
        if(!usable())return;
        if(!tickOpen){abort(Reason.UNSPECIFIED,"CLIENT_TICK_BRACKET: endTick requires beginTick",null);return;}
        beginWork();
        int count=0;for(Slot slot:slots.values())iteration[count++]=slot;
        int start=count==0?0:Math.floorMod(roundRobin,count);int visited=0;
        Slot continuation=slot(resumeBaseline);
        if(continuation==null||continuation.builder==null)resumeBaseline=null;
        else for(int i=0;i<count;i++)if(iteration[i]==continuation){start=i;break;}
        try{
            while(visited<count&&active()&&control.cellsLast<settings.cellsPerTick()&&timeAvailable()){
                Slot slot=iteration[(start+visited)%count];visited++;
                if(slot(slot.ref)!=slot)continue;
                if(!slot.source.current(slot.ref)){unload(slot.ref,Reason.CHUNK_UNLOAD);continue;}
                if(slot.builder!=null){
                    while(active()&&slot(slot.ref)==slot&&slot.builder!=null&&!slot.builder.ready()&&control.cellsLast<settings.cellsPerTick()&&timeAvailable()){
                        int remaining=(int)Math.min(settings.budgetCheckCells(),settings.cellsPerTick()-control.cellsLast);
                        BaselineBuilder builder=slot.builder;long before=builder.reads();int copied;
                        try{copied=builder.copy(remaining,()->control.accepting);}finally{long reads=builder.reads()-before;control.cellsLast+=reads;control.cellsTotal+=reads;}
                        if(copied==0)break;
                    }
                    if(active()&&slot(slot.ref)==slot&&slot.builder!=null&&slot.builder.ready()&&timeAvailable())freeze(slot);
                    // Finish one admitted incarnation before scattering work across distant sections.
                    // This also retains a completed copy whose freeze could not enter this tick's budget.
                    if(active()&&slot(slot.ref)==slot&&slot.builder!=null){resumeBaseline=slot.ref;break;}
                    if(slot.ref.equals(resumeBaseline))resumeBaseline=null;
                }else if(slot.auxDirty&&timeAvailable())refreshAux(slot);
            }
            // Observer work may consume the entire slice before the first visit; it must not skip the centre.
            roundRobin=count==0?0:(start+visited)%count;
            control.maxCells=Math.max(control.maxCells,control.cellsLast);
            if(active())offer(new Pulse(new Stamp(timeUs(),eventSeq,tickSeq)),128,null);
        }catch(Exception ex){abort(Reason.UNSPECIFIED,"CAPTURE_READ: "+ex,null);}
        finally{Arrays.fill(iteration,null);endWork();control.lastTickNanos=workNanos;tickOpen=false;}
    }
    private CaptureAux aux(Slot slot){
        CaptureAux aux=Objects.requireNonNull(slot.source.snapshotAux(slot.ref));
        if(aux.blockLight()==null||aux.skyLight()==null||aux.blockLight().size()!=0&&aux.blockLight().size()!=2048||aux.skyLight().size()!=0&&aux.skyLight().size()!=2048
            ||aux.attachments().size()>16||CaptureCost.aux(aux)>512L*1024)throw new IllegalArgumentException("Auxiliary channel admission cap");
        if(aux.biome()!=null&&(aux.biome().palette().isEmpty()||aux.biome().palette().size()>64||aux.biome().packed().size()>48))throw new IllegalArgumentException("Biome admission cap");
        return aux;
    }
    private void freeze(Slot slot){
        if(slot.builder==null||slot.builder.cursor()==0||tickEvents>=settings.eventChangesPerTick())return;
        freeze(slot,aux(slot));
    }
    private void freeze(Slot slot,CaptureAux aux){
        if(!active()||slot(slot.ref)!=slot||slot.builder==null||slot.builder.cursor()==0||tickEvents>=settings.eventChangesPerTick())return;
        Stamp stamp=nextStamp(false);if(stamp==null)return;
        BaselineBuilder builder=slot.builder;FrozenSection data=builder.transfer(aux);if(data==null)return;
        boolean queued=offer(new Frozen(data,stamp),data.bytes+128,stamp);builder.close();slot.builder=null;slot.auxDirty=false;
        if(queued){accepted(stamp);control.frozen++;}
    }
    private void refreshAux(Slot slot){
        if(tickEvents>=settings.eventChangesPerTick())return;CaptureAux aux=aux(slot);if(!active()||slot(slot.ref)!=slot)return;
        Stamp stamp=nextStamp(false);if(stamp==null)return;if(offer(new Auxiliary(slot.ref,aux,stamp),CaptureCost.aux(aux)+512,stamp)){slot.auxDirty=false;accepted(stamp);}
    }
    void prepareFinish(){
        if(closed)return;if(!owner())throw new IllegalStateException("Capture preparation must run on client owner");
        if(control.accepting){
            // Transfer only copied cells and mark missing auxiliary data as unknown.
            try{int n=0;for(Slot slot:slots.values())iteration[n++]=slot;for(int i=0;i<n&&active();i++){Slot slot=iteration[i];if(slot(slot.ref)==slot&&slot.builder!=null&&slot.builder.cursor()>0&&slot.source.current(slot.ref))freeze(slot,CaptureAux.UNKNOWN);}}
            catch(Exception ex){abort(Reason.UNSPECIFIED,"PARTIAL_FREEZE: "+ex,null);}
            finally{Arrays.fill(iteration,null);}
        }
    }
    void finish(Reason reason){
        if(closed)return;if(!owner())throw new IllegalStateException("Capture close must run on client owner");
        if(control.accepting){
            prepareFinish();
            if(control.accepting)control.terminate(new Terminal(new Stamp(timeUs(),eventSeq,tickSeq),reason,"Explicit capture stop",true,null,0));
        }
        close();mailbox.signal();
    }
    private void abort(Reason reason,String detail,Stamp failure){
        if(!owner())throw new IllegalStateException("Producer failure outside client owner");
        Long firstMissing=failure==null?null:failure.eventSeq();long missingStart=failure==null?lastUs:failure.timeUs();Stamp gap=null;
        try{gap=allocateStamp();}catch(RuntimeException exhausted){detail+="; GAP_ID_UNAVAILABLE: "+exhausted.getClass().getSimpleName();}
        control.terminate(new Terminal(gap,reason,detail,false,firstMissing,missingStart));close();mailbox.signal();
    }
    void fail(Reason reason,String detail){if(usable())abort(reason,detail,null);}
    CaptureTelemetry telemetry(){
        if(!owner())return control.snapshot();Map<SectionRef,Integer> cursors=new LinkedHashMap<>();int builders=0;
        for(Slot slot:slots.values())if(slot.builder!=null){cursors.put(slot.ref,slot.builder.cursor());builders++;}
        return new CaptureTelemetry(control.cellsLast,control.maxCells,control.cellsTotal,slots.size(),builders,control.frozen,cursors,mailbox.owned(),mailbox.peak(),control.events,control.blocks,control.noops,control.foreign,
            control.checkpoints,control.workerFrames,budget.used(),budget.peak(),control.replacements,control.lastTickNanos,control.workerTerminated,control.failure);
    }
    private void clearSlots(){for(Slot slot:slots.values())slot.close();slots.clear();resumeBaseline=null;Arrays.fill(iteration,null);}
    @Override public void close(){if(closed)return;closed=true;clearSlots();dictionary.close();envelope.close();control.releaseProducer();}
}
