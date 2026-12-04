package dev.expertpvp.replay.capture;

import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.storage.*;
import java.util.ArrayDeque;
import java.util.Map;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

/** The mailbox contains only these immutable data commands, never SectionSource or platform references. */
final class CaptureCommands {
    private CaptureCommands(){}
    interface Command { }
    record Definition(FrameType type,Payload payload,long timeUs) implements Command { }
    record Open(SectionRef section,Stamp stamp) implements Command { }
    record Frozen(FrozenSection section,Stamp stamp) implements Command { }
    record Auxiliary(SectionRef section,CaptureAux aux,Stamp stamp) implements Command { }
    record Data(TimedEvent event) implements Command { }
    record Pulse(Stamp stamp) implements Command { }
    /** stamp is a client-allocated fresh GAP identity, or null when no further ID can be allocated. */
    record Terminal(Stamp stamp,Reason reason,String detail,boolean complete,Long firstMissingSeq,long missingStartUs){ }
    /** Only the client builder may transfer this owned array. There is no mutable array accessor. */
    static final class FrozenSection {
        final SectionRef ref;final CaptureAux aux;private final int[] states;
        final boolean full;final long bytes;
        FrozenSection(SectionRef ref,int[] exclusivelyOwned,CaptureAux aux,boolean full){
            if(exclusivelyOwned.length!=4096)throw new IllegalArgumentException("Section size");this.ref=ref;states=exclusivelyOwned;this.aux=aux;this.full=full;bytes=4096L*4+CaptureCost.aux(aux)+256;
        }
        int state(int index){return states[index];}
    }
    static final class Control {
        final ByteBudget budget;final Mailbox mailbox;
        final CompletableFuture<Void> started=new CompletableFuture<>();
        final CompletableFuture<CaptureResult> finished=new CompletableFuture<>();
        final AtomicReference<Terminal> terminal=new AtomicReference<>();
        volatile boolean accepting=true,workerTerminated,producerReleased;
        volatile CaptureStatus status=CaptureStatus.STARTING;
        volatile String failure="";
        volatile long cellsLast,maxCells,cellsTotal,frozen,events,blocks,noops,foreign,checkpoints,workerFrames,replacements,lastTickNanos;
        // Client-owned accepted tail survives producer retirement. No live references or per-event copies.
        volatile Stamp lastAcceptedStamp;volatile EpochSpec lastAcceptedEpoch;volatile long lastAcceptedEpochId;
        private CaptureResult pending;
        Control(ByteBudget budget,Mailbox mailbox){this.budget=budget;this.mailbox=mailbox;}
        synchronized void terminate(Terminal value){
            if(status==CaptureStatus.IO_FAILED||status==CaptureStatus.QUOTA_REACHED||status==CaptureStatus.READY)return;
            if(terminal.compareAndSet(null,value)){accepting=false;status=value.complete()?CaptureStatus.SEALING:CaptureStatus.INCOMPLETE;failure=value.detail();}
        }
        synchronized void failed(CaptureStatus state,String detail){accepting=false;status=state;failure=detail;}
        synchronized void releaseProducer(){producerReleased=true;completeIfReleased();}
        synchronized void workerFinished(CaptureStatus state,Path journal,Path part,Path manifest,String detail){
            accepting=false;status=state;failure=detail;workerTerminated=true;pending=new CaptureResult(state,journal,part,manifest,detail,snapshot());completeIfReleased();
        }
        private void completeIfReleased(){if(workerTerminated&&producerReleased&&pending!=null&&!finished.isDone())finished.complete(new CaptureResult(pending.status(),pending.journal(),pending.part(),pending.manifest(),pending.reason(),snapshot()));}
        CaptureTelemetry snapshot(){return new CaptureTelemetry(cellsLast,maxCells,cellsTotal,0,0,frozen,Map.of(),mailbox.owned(),mailbox.peak(),events,blocks,noops,foreign,checkpoints,workerFrames,budget.used(),budget.peak(),replacements,lastTickNanos,workerTerminated,failure);}
    }
    static final class Mailbox {
        private final long cap;private final ByteBudget budget;private ArrayDeque<Envelope> queue=new ArrayDeque<>();
        private long owned,peak;private boolean sealed;
        Mailbox(long cap,ByteBudget budget){this.cap=cap;this.budget=budget;}
        synchronized boolean offer(Command command,long bytes)throws EprjException{
            if(sealed||bytes<128||bytes>cap-owned)return false;
            var reservation=budget.reserve(bytes);Envelope entry=new Envelope(this,command,bytes,reservation);
            queue.addLast(entry);owned+=bytes;peak=Math.max(peak,owned);notifyAll();return true;
        }
        synchronized Envelope take(Control control)throws InterruptedException{
            while(!sealed&&queue.isEmpty()&&control.terminal.get()==null)wait();return queue.pollFirst();
        }
        synchronized Envelope poll(){return queue.pollFirst();}
        synchronized void signal(){notifyAll();}
        synchronized long owned(){return owned;}synchronized long peak(){return peak;}
        synchronized void released(long bytes){owned-=bytes;notifyAll();}
        void discard(){Envelope next;while((next=poll())!=null)next.close();}
        void closeAndDiscard(){synchronized(this){sealed=true;notifyAll();}discard();synchronized(this){queue=new ArrayDeque<>(1);}}
    }
    static final class Envelope implements AutoCloseable {
        final Command command;final long bytes;private final Mailbox mailbox;private final ByteBudget.Reservation reservation;private boolean closed;
        Envelope(Mailbox mailbox,Command command,long bytes,ByteBudget.Reservation reservation){this.mailbox=mailbox;this.command=command;this.bytes=bytes;this.reservation=reservation;}
        public void close(){if(closed)return;closed=true;reservation.close();mailbox.released(bytes);}
    }
}
