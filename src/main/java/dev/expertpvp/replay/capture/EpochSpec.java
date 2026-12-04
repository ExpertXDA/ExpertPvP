package dev.expertpvp.replay.capture;

import dev.expertpvp.replay.model.EprjModel.Reason;

public record EpochSpec(String dimensionKey,long originX,long originY,long originZ,Reason reason,Long roundId){ }
