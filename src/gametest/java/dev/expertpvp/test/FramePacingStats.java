package dev.expertpvp.test;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

/** Bounded test-only wall-clock frame sampler. CSV IO happens only after measurement stops. */
public final class FramePacingStats {
    private static final int LIMIT = 1_000_000;
    private static long[] wallNanos, renderNanos;
    private static long previous, omitted;
    private static int count;
    private FramePacingStats() { }
    public static void begin() {
        wallNanos = new long[LIMIT]; renderNanos = new long[LIMIT];
        count = 0; previous = 0; omitted = 0;
    }
    public static void frame(long renderDurationNanos) {
        if (wallNanos == null) return;
        long now = System.nanoTime();
        if (previous != 0) {
            if (count < LIMIT) {
                wallNanos[count] = now - previous;
                renderNanos[count++] = renderDurationNanos;
            } else omitted++;
        }
        previous = now;
    }
    public static Map<String, Object> finish(Path csv) throws IOException {
        Map<String, Object> result = new LinkedHashMap<>();
        if (wallNanos == null || count == 0) {
            result.put("status", "NOT_RUN"); return result;
        }
        try (BufferedWriter writer = Files.newBufferedWriter(csv)) {
            writer.write("frame,wallIntervalNs,runTickDurationNs\n");
            for (int i = 0; i < count; i++)
                writer.write(i + "," + wallNanos[i] + "," + renderNanos[i] + "\n");
        }
        long[] sorted = Arrays.copyOf(wallNanos, count); Arrays.sort(sorted);
        int slowCount = Math.max(1, (int) Math.ceil(count * .01));
        double slowTotal = 0;
        for (int i = count - slowCount; i < count; i++) slowTotal += sorted[i];
        result.put("status", omitted == 0 ? "PASS" : "FAIL");
        result.put("sampleCount", count); result.put("omittedFrames", omitted);
        result.put("p50WallFrameMs", percentile(sorted, .50) / 1e6);
        result.put("p95WallFrameMs", percentile(sorted, .95) / 1e6);
        result.put("p99WallFrameMs", percentile(sorted, .99) / 1e6);
        result.put("medianInstantaneousFps", 1e9 / percentile(sorted, .50));
        result.put("onePercentLowFps", 1e9 / (slowTotal / slowCount));
        result.put("onePercentLowDefinition", "Reciprocal of mean wall interval among slowest ceil(1% * n) frames");
        result.put("wallIntervalDefinition", "Monotonic interval between Minecraft.runTick RETURN callbacks; includes normal frame pacing");
        result.put("samplerArraysBytes", 2L * LIMIT * Long.BYTES);
        result.put("csv", csv.getFileName().toString());
        wallNanos = null; renderNanos = null;
        return result;
    }
    private static double percentile(long[] values, double quantile) {
        return values[Math.clamp((int) Math.ceil(values.length * quantile) - 1, 0, values.length - 1)];
    }
}
