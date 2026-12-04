package dev.expertpvp.review;

import dev.expertpvp.appearance.AppearanceState;
import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class ReviewExportBarrierTest {
    @TempDir Path root;
    @Test void anotherStoreSeesPendingWriteUntilActualIoCompletesEvenIfUiFutureWasCancelled()throws Exception {
        var atCommit=new CountDownLatch(1);var finish=new CountDownLatch(1);
        try(var writing=new ReviewAnnotationStore(root,ignored->{},target->{
            atCommit.countDown();try{if(!finish.await(5,TimeUnit.SECONDS))throw new IOException("QA barrier timeout");}
            catch(InterruptedException interrupted){Thread.currentThread().interrupt();throw new IOException(interrupted);}
        });var reopened=new ReviewAnnotationStore(root,ignored->{})){
            var model=new ReviewModel(ReviewFixture.data(),AppearanceState.defaults(),writing.sessionId(),()->0);
            var note=model.addNote(ReviewFixture.HP,"подтверждённая заметка",10);var result=writing.save(0,note);
            assertTrue(atCommit.await(5,TimeUnit.SECONDS));assertTrue(ReviewAnnotationStore.writePending(reopened.file(ReviewFixture.SOURCE)));
            result.cancel(false);assertTrue(result.isCancelled());assertTrue(ReviewAnnotationStore.writePending(reopened.file(ReviewFixture.SOURCE)));
            finish.countDown();long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
            while(ReviewAnnotationStore.writePending(reopened.file(ReviewFixture.SOURCE))&&System.nanoTime()<deadline)Thread.sleep(1);
            assertFalse(ReviewAnnotationStore.writePending(reopened.file(ReviewFixture.SOURCE)));
            assertEquals(note,reopened.load(ReviewFixture.SOURCE).get(5,TimeUnit.SECONDS));
        }finally{finish.countDown();}
    }
}
