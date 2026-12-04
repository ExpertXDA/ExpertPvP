package dev.expertpvp.replay.capture;

import dev.expertpvp.replay.model.EprjModel.SectionRef;
import java.util.Map;

/**
 * Explicit diagnostics call only. No telemetry allocation is performed by the disabled tick path.
 * builderCursors contains only pending builders. Cursor 4096 can still await freeze admission;
 * an active registered section leaves this map only after its freeze has been accepted.
 */
public record CaptureTelemetry(long cellsCopiedLastTick,long maxCellsCopiedPerTick,long totalCellsCopied,
                               int registeredSections,int builders,long frozenSections,Map<SectionRef,Integer> builderCursors,
                               long queueOwnedBytes,long queuePeakBytes,long eventsCaptured,long blockEvents,
                               long noOpIgnored,long foreignThreadRejected,long checkpoints,long workerFrames,
                               long managedUsedBytes,long managedPeakBytes,long replacements,long lastTickNanos,
                               boolean workerTerminated,String failureReason){
    public static final CaptureTelemetry DISABLED=new CaptureTelemetry(0,0,0,0,0,0,Map.of(),0,0,0,0,0,0,0,0,0,0,0,0,true,"");
    public CaptureTelemetry{builderCursors=Map.copyOf(builderCursors);}
    public long copiedCellsLastTick(){return cellsCopiedLastTick;}public long maxCellsCopiedTick(){return maxCellsCopiedPerTick;}
    public long pendingQueueBytes(){return queueOwnedBytes;}public long highWater(){return queuePeakBytes;}
}
