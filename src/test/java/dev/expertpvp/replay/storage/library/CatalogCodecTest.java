package dev.expertpvp.replay.storage.library;

import dev.expertpvp.modules.MatchManifest;
import dev.expertpvp.replay.storage.fs.FileIdentity;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static dev.expertpvp.replay.storage.library.StorageModel.*;

class CatalogCodecTest {
    private static String text(byte[] bytes) { return new String(bytes,StandardCharsets.UTF_8); }
    private static Recording recording() {
        UUID id=UUID.randomUUID();var identity=new FileIdentity("0".repeat(16),"1".repeat(32),"native-identity-only",8,"2".repeat(64),1);
        return new Recording(id,id,2,123,Placement.TEMP,Publication.READY,Operation.SAVE_PENDING_MOVE,true,false,false,0,
            Map.of(Role.JOURNAL,new FileRef(Role.JOURNAL,8,"2".repeat(64),identity)),"protected before move");
    }
    @Test void roundTripKeepsSaveProtectionAndExactPhysicalIdentity() {
        var recording=recording();assertEquals(recording,CatalogCodec.recording(text(CatalogCodec.encode(recording))));
        UUID view=UUID.randomUUID(),source=UUID.randomUUID();var manifest=new MatchManifest(view,1,"RECORDED",List.of(new MatchManifest.RoundRef(source,1,0,100L,"UNKNOWN","manual",1)),
            List.of(new MatchManifest.SegmentRef(recording.id(),source,recording.id()+".eprj",0,100,1,10,false,"")),true,"");
        var companionIdentity=new FileIdentity("3".repeat(16),"4".repeat(32),"native-companion-identity",12,"5".repeat(64),1);UUID namespace=view;
        var model=new View(view,1,123,List.of(recording.id()),List.of(source),manifest,false,true,false,false,namespace,List.of(new CompanionFileRef(source+".combat.json",12,"5".repeat(64),companionIdentity)),"");
        assertEquals(model,CatalogCodec.view(text(CatalogCodec.encode(model))));assertTrue(CatalogCodec.summarize(model).imported());
        String legacy=text(CatalogCodec.encode(new View(view,1,123,List.of(recording.id()),List.of(source),manifest,false,true,false,false,namespace,""))).replace("\"schemaVersion\":2","\"schemaVersion\":1").replace(",\"companions\":[]","");
        assertTrue(CatalogCodec.view(legacy).companions().isEmpty(),"Schema1 views remain readable with no invented ownership");
    }
    @Test void duplicateUnknownMissingAndTrailingFieldsFailClosed() {
        String valid=text(CatalogCodec.encode(recording()));
        for(String invalid:List.of(valid.replace("\"schemaVersion\":1","\"schemaVersion\":1,\"schemaVersion\":1"),
            valid.replace("\"schemaVersion\":1","\"schemaVersion\":1,\"class\":\"anything\""),valid+"{}",
            valid.replace("\"saved\":true,",""),valid.replace("\"revision\":2","\"revision\":2.0"),valid.replace("\"schemaVersion\":1","\"schemaVersion\":2")))
            assertThrows(IllegalArgumentException.class,()->CatalogCodec.recording(invalid));
    }
    @Test void importedPathInstructionsAndIdentityLengthMismatchAreRejected() {
        String valid=text(CatalogCodec.encode(recording()));
        assertThrows(IllegalArgumentException.class,()->CatalogCodec.recording(valid.replace("\"JOURNAL\":{","\"../../outside\":{")));
        assertThrows(IllegalArgumentException.class,()->CatalogCodec.recording(valid.replace("\"size\":8","\"size\":9")));
        assertThrows(IllegalArgumentException.class,()->CatalogCodec.recording(" ".repeat(CatalogCodec.RECORDING_BYTES+1)));
    }
}
