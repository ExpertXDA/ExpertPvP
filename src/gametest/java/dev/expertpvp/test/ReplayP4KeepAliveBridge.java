package dev.expertpvp.test;

/** Test-mod-only controlled server challenge; false leaves a pending vanilla challenge untouched. */
public interface ReplayP4KeepAliveBridge {
    boolean expertpvp$p4Challenge(long challenge);
}
