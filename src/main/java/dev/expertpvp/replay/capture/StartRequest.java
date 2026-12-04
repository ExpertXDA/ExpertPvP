package dev.expertpvp.replay.capture;

import dev.expertpvp.replay.model.EprjModel.*;
import java.nio.file.Path;
import java.util.Objects;

/** Explicit trusted controller input. Constructing this record does not create files or start capture. */
public record StartRequest(Path targetEprj,Header header,Meta meta,EpochSpec initialEpoch){
    public StartRequest{Objects.requireNonNull(targetEprj);Objects.requireNonNull(header);Objects.requireNonNull(meta);Objects.requireNonNull(initialEpoch);}
}
