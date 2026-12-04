package dev.expertpvp.replay.capture;

import java.nio.file.Path;

/** READY is returned only after actual writer commit. INCOMPLETE retains a non-READY .part prefix. */
public record CaptureResult(CaptureStatus status,Path journal,Path part,Path manifest,String reason,CaptureTelemetry telemetry){ }
