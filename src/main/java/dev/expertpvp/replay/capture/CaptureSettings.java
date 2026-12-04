package dev.expertpvp.replay.capture;

import dev.expertpvp.replay.storage.EprjLimits;

/** Live capture admission. CPU time is cooperative; cell/event/byte counts are strict. */
public record CaptureSettings(int cellsPerTick,int eventChangesPerTick,long cooperativeNanos,int budgetCheckCells,
                              int residentSections,int entityTracks,int participantReserve,long queueBytes,
                              long checkpointIntervalUs,EprjLimits storageLimits){
    public static final CaptureSettings DEFAULT=new CaptureSettings(4096,2048,750_000,64,512,64,16,8L*1024*1024,2_000_000,EprjLimits.DEFAULT);
    public CaptureSettings{
        if(cellsPerTick<1||cellsPerTick>8192||eventChangesPerTick<1||eventChangesPerTick>2048||cooperativeNanos<1
            ||budgetCheckCells<1||budgetCheckCells>64||residentSections<1||residentSections>512||entityTracks<1||entityTracks>256
            ||participantReserve<0||participantReserve>entityTracks||queueBytes<128||queueBytes>8L*1024*1024
            ||checkpointIntervalUs<1||checkpointIntervalUs>2_000_000||storageLimits==null)throw new IllegalArgumentException("Invalid capture admission settings");
    }
    public CaptureSettings withCellsPerTick(int count){return new CaptureSettings(count,eventChangesPerTick,cooperativeNanos,budgetCheckCells,residentSections,entityTracks,participantReserve,queueBytes,checkpointIntervalUs,storageLimits);}
    public CaptureSettings withQueueBytes(long bytes){return new CaptureSettings(cellsPerTick,eventChangesPerTick,cooperativeNanos,budgetCheckCells,residentSections,entityTracks,participantReserve,bytes,checkpointIntervalUs,storageLimits);}
    public CaptureSettings withMaxFileBytes(long bytes){return new CaptureSettings(cellsPerTick,eventChangesPerTick,cooperativeNanos,budgetCheckCells,residentSections,entityTracks,participantReserve,queueBytes,checkpointIntervalUs,storageLimits.withMaxFileBytes(bytes));}
}
