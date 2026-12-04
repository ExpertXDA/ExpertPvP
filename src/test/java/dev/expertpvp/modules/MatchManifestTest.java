package dev.expertpvp.modules;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

final class MatchManifestTest {
    @Test void incrementalRecordedRoundsPreserveImmutableSnapshotsAndPublicLists(){
        UUID match=UUID.randomUUID();var first=new MatchManifest.RoundRef(match,1,10,null,"UNKNOWN","profile",1);
        MatchManifest original=new MatchManifest(match,1,"RECORDED",List.of(first),List.of(),false,"");
        MatchManifest second=original.appendRecordedRound(new MatchManifest.RoundRef(match,2,20,null,"UNKNOWN","profile",1),false);
        MatchManifest ended=second.finishRecordedRound(2,30,"WIN",false);
        assertEquals(1,original.rounds().size());assertNull(original.rounds().getFirst().endUs());
        assertEquals(List.of(1L,2L),second.rounds().stream().map(MatchManifest.RoundRef::roundId).toList());assertNull(second.rounds().getLast().endUs());
        assertEquals(30L,ended.rounds().getLast().endUs());assertEquals("WIN",ended.rounds().getLast().outcome());
        assertThrows(UnsupportedOperationException.class,()->ended.rounds().add(first));
        assertThrows(IllegalArgumentException.class,()->ended.appendRecordedRound(new MatchManifest.RoundRef(match,2,40,null,"UNKNOWN","profile",1),false));
        assertThrows(IllegalArgumentException.class,()->new MatchManifest(match,1,"RECORDED",List.of(first,first),List.of(),false,""));
    }
}
