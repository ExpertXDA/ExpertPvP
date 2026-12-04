package dev.expertpvp.replay.capture;

import dev.expertpvp.replay.model.EprjModel.SectionRef;

/** CLIENT THREAD ONLY. This object and its implementation are never put into the worker mailbox. */
public interface SectionSource {
    int readCell(SectionRef section,int localIndex);
    CaptureAux snapshotAux(SectionRef section);
    boolean current(SectionRef section);
}
