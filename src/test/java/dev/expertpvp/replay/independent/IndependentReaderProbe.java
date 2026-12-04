package dev.expertpvp.replay.independent;

import dev.expertpvp.replay.storage.EprjException;
import dev.expertpvp.replay.storage.EprjJournalReader;
import dev.expertpvp.replay.storage.EprjLimits;

import java.nio.file.Path;

/** Forked with a hard JVM heap limit by the hostile-input tests. This is not a game entrypoint. */
public final class IndependentReaderProbe {
    private IndependentReaderProbe() { }

    public static void main(String[] arguments) {
        if (arguments.length != 1) throw new IllegalArgumentException("Expected one corpus file");
        long begin = System.nanoTime();
        try (var reader = new EprjJournalReader(Path.of(arguments[0]), EprjLimits.DEFAULT)) {
            System.out.println("{\"status\":\"" + escaped(reader.status().toString()) + "\",\"frames\":"
                    + reader.frameCount() + ",\"seconds\":" + (System.nanoTime() - begin) / 1e9
                    + ",\"telemetry\":\"" + escaped(reader.telemetry().toString()) + "\"}");
        } catch (EprjException exception) {
            System.out.println("{\"status\":\"REJECTED\",\"code\":\"" + escaped(exception.code())
                    + "\",\"reason\":\"" + escaped(exception.getMessage()) + "\",\"seconds\":" + (System.nanoTime() - begin) / 1e9 + "}");
            System.exit(2);
        } catch (Throwable failure) {
            System.out.println("{\"status\":\"UNEXPECTED_FAILURE\",\"reason\":\"" + escaped(failure.toString()) + "\"}");
            failure.printStackTrace(System.err);
            System.exit(3);
        }
    }

    private static String escaped(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\r", "\\r").replace("\n", "\\n");
    }
}
