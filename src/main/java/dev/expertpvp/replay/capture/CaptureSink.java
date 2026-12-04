package dev.expertpvp.replay.capture;

import dev.expertpvp.replay.model.EprjModel.*;
import java.util.Map;

/** Passive platform boundary. Adapter checks active BEFORE reading live data or creating DTOs. */
public interface CaptureSink {
    boolean active();
    CaptureContext context();
    int blockState(String key,Map<String,String> properties);
    int entityType(String typeKey,String adapterKey,int adapterVersion,long capabilityMask);
    int equipment(EquipmentDescriptor descriptor);
    long nextTrackId();
    SectionRef acquireSection(SectionPos position,SectionSource source);
    void invalidateSection(SectionRef section,Reason reason);
    SectionRef replaceSection(SectionPos position,SectionSource source);
    void unloadSection(SectionRef section,Reason reason);
    void auxChanged(SectionRef section);
    boolean blockCommit(SectionRef section,int localIndex,int before,int after,Provenance provenance);
    boolean emit(Event event);
    boolean worldChanged(String dimensionKey,long originX,long originY,long originZ,Reason reason);
    void fail(Reason reason,String detail);
    long cooperativeNanosRemaining();
    void runCaptureWork(Runnable action);
    void beginTick(long clientTickSeq);
    void endTick();
}
