package dev.expertpvp.replay.storage.transport;

import dev.expertpvp.modules.StoredSummaryProjectionReader;
import dev.expertpvp.replay.storage.ByteBudget;
import dev.expertpvp.review.ReviewAnnotationCodec;
import java.io.*;
import java.nio.*;
import java.nio.charset.*;
import java.util.*;
import static dev.expertpvp.replay.storage.transport.TransportModel.*;
import static dev.expertpvp.replay.storage.transport.TransportIo.require;

/** Closed validation shares the streaming summary parser; it never retains an Archive event list. */
final class CompanionValidator {
    private CompanionValidator(){}
    static void validate(Kind kind,UUID expected,InputStream input,ByteBudget budget,Cancellation cancel)throws IOException{
        cancel.check();
        if(kind==Kind.RAW_SUMMARY){StoredSummaryProjectionReader.validateStream(expected,input,budget,cancel::cancelled);cancel.check();return;}
        require(kind==Kind.RAW_NOTES,"COMPANION_KIND","Unknown raw companion kind");
        try(var memory=budget.reserve(8L*1024*1024)){
            byte[] bytes=input.readNBytes((int)NOTES_LIMIT+1);require(bytes.length<=NOTES_LIMIT,"COMPANION_LIMIT","Notes exceed byte cap");
            String json=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
            var notes=ReviewAnnotationCodec.decode(json);require(expected.equals(notes.sourceMatchId()),"COMPANION_IDENTITY","Notes refer to another source match");cancel.check();
        }catch(IllegalArgumentException|IllegalStateException failure){throw new IOException("COMPANION_INVALID",failure);}
    }
}
