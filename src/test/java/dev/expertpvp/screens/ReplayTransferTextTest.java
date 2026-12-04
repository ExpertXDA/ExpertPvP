package dev.expertpvp.screens;

import dev.expertpvp.i18n.UiText;
import dev.expertpvp.replay.storage.EprjException;
import dev.expertpvp.replay.storage.library.ReplayStorageService.RecordingInfo;
import dev.expertpvp.replay.storage.library.StorageModel.*;
import dev.expertpvp.replay.storage.transport.ReplayTransferService.Status;
import org.junit.jupiter.api.Test;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class ReplayTransferTextTest {
    private static RecordingInfo recording(Placement placement,Publication publication,Operation operation,long bytes){return new RecordingInfo(UUID.randomUUID(),1,publication,placement,true,false,operation,bytes,"RAW_INTERNAL_DIAGNOSTIC");}
    @Test void saveLabelWaitsForEveryPhysicalSegmentAndDoesNotHideUncertainty(){
        var saved=recording(Placement.SAVED,Publication.READY,Operation.NONE,1000);var partial=recording(Placement.SAVED,Publication.RECOVERED_PARTIAL,Operation.NONE,1000);
        assertEquals("Saved",ReplayTransferText.saveLabel(true,List.of(saved,partial)));
        assertEquals("Pending move",ReplayTransferText.saveLabel(true,List.of(saved,recording(Placement.TEMP,Publication.READY,Operation.SAVE_PENDING_MOVE,1000))));
        assertEquals("Protected",ReplayTransferText.saveLabel(true,List.of(saved,recording(Placement.SAVED,Publication.READY,Operation.CLOSE_UNCERTAIN,1000))));
        assertEquals("Protected",ReplayTransferText.saveLabel(true,List.of(recording(Placement.TEMP,Publication.WRITING,Operation.NONE,1000))));
        assertEquals("No recording file",ReplayTransferText.saveLabel(true,List.of(recording(Placement.SAVED,Publication.READY,Operation.NONE,0))));
        assertEquals("No recording file",ReplayTransferText.saveLabel(true,List.of()));assertEquals("Save",ReplayTransferText.saveLabel(false,List.of(saved)));
    }
    @Test void transferStatusesRemainDistinctLocalizedProductMessages(){
        var messages=new HashSet<String>();for(var status:Status.values()){String text=ReplayTransferText.result(status);assertTrue(text.matches(".*[A-Za-z].*"));assertFalse(text.contains(status.name()));assertTrue(messages.add(text));}
        assertEquals("Imported recording saved separately. Original unchanged",ReplayTransferText.result(Status.IMPORTED_SAVED));
        assertTrue(ReplayTransferText.result(Status.CLOSE_UNCERTAIN).contains("unconfirmed"));assertTrue(ReplayTransferText.result(Status.STALE_SOURCE).contains("reopen"));assertTrue(ReplayTransferText.result(Status.UNSUPPORTED).contains("safely"));
        assertFalse(ReplayTransferText.result(Status.IO_FAILED).contains("created"));assertFalse(ReplayTransferText.result(Status.CANCELLED).contains("recording saved separately"));
    }
    @Test void importInspectionDescribesIntegrityWithoutClaimingAuthenticity(){String result=UiText.tr("expertpvp.ui.verified_recordings_6cbaaa01");assertTrue(result.contains("Format and checksums valid"));assertTrue(result.contains("authenticity not verified"));assertTrue(UiText.tr("expertpvp.ui.imported_review_content_is_untrusted_a70ec5c5").contains("outcome, metrics, names, latency, imported notes"));}
    @Test void technicalPathsAndProtocolDiagnosticsNeverBecomeScreenInstructions(){
        String sensitive="C:/private/user/RAW_INTERNAL_AUTH_CANARY";
        for(Throwable failure:List.of(new IOException(sensitive),new CompletionException(new EprjException("PRIVACY_UNSUPPORTED",sensitive)),new CompletionException(new FileAlreadyExistsException(sensitive)),new ExecutionException(new NoSuchFileException(sensitive)),new EprjException("TRANSPORT_CLOSE_UNCERTAIN",sensitive),new CancellationException(sensitive))){String text=ReplayTransferText.error(failure);assertFalse(text.contains("RAW_INTERNAL"));assertFalse(text.contains("C:/"));assertFalse(text.contains("PRIVACY_UNSUPPORTED"));assertTrue(text.matches(".*[A-Za-z].*"));}
        assertTrue(ReplayTransferText.error(new FileAlreadyExistsException(sensitive)).contains("another path"));assertEquals(ReplayTransferText.privacyUnavailable(),ReplayTransferText.error(new EprjException("PRIVACY_UNSUPPORTED",sensitive)));assertEquals(ReplayTransferText.result(Status.CLOSE_UNCERTAIN),ReplayTransferText.error(new EprjException("TRANSPORT_CLOSE_UNCERTAIN",sensitive)));
    }
}
