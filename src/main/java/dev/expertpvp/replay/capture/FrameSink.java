package dev.expertpvp.replay.capture;

import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.storage.*;
import java.io.IOException;
import java.nio.file.Path;

/** Worker-only IO seam; tests may inject a slow/failing writer without blocking the producer. */
public interface FrameSink extends AutoCloseable {
    void append(Frame frame)throws IOException;
    EprjJournalWriter.CommitResult commit(Reason reason)throws IOException;
    Path targetPath();
    Path partPath();
    Path manifestPath();
    @Override void close()throws IOException;
    @FunctionalInterface interface Factory {
        FrameSink open(StartRequest request,CaptureSettings settings,ByteBudget sharedBudget)throws IOException;
    }
    Factory JOURNAL=(request,settings,budget)->wrap(new EprjJournalWriter(request.targetEprj(),request.header(),settings.storageLimits(),EprjJournalWriter.FaultInjector.NONE,budget));
    static FrameSink wrap(EprjJournalWriter writer){return new FrameSink(){
        public void append(Frame frame)throws IOException{writer.append(frame);}
        public EprjJournalWriter.CommitResult commit(Reason reason)throws IOException{return writer.commit(reason);}
        public Path targetPath(){return writer.targetPath();}public Path partPath(){return writer.partPath();}public Path manifestPath(){return writer.manifestPath();}
        public void close()throws IOException{writer.close();}
    };}
}
