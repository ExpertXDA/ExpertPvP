package dev.expertpvp.replay.independent.p5;

import dev.expertpvp.modules.ModuleSettings;
import dev.expertpvp.replay.storage.library.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Literal public policy predicates; this suite makes no filesystem, UI or cleanup-publication claim. */
final class IndependentP5RetentionRulesTest {
    private static final long DAY=86_400_000L,TWO_GIB=2_147_483_648L;
    private static final ReplayRetention.Policy KEEP=new ReplayRetention.Policy(ModuleSettings.Retention.KEEP_TEMP,7,20,TWO_GIB);
    private static final ReplayRetention.Policy DELETE=new ReplayRetention.Policy(ModuleSettings.Retention.DELETE_AFTER_REVIEW,7,20,TWO_GIB);
    private static StorageModel.View view(long created,boolean reviewed,boolean saved,boolean pinned,boolean delete){return new StorageModel.View(new UUID(5,1),1,created,List.of(),List.of(),null,reviewed,saved,pinned,delete,null,"QA_LITERAL_POLICY_ONLY");}

    @Test void ret05SevenDaysTwentyMatchesAndTwoGiBAreIndependentInclusiveBoundaries(){
        assertFalse(ReplayRetention.expired(1000,1000+7*DAY-1,7));assertTrue(ReplayRetention.expired(1000,1000+7*DAY,7));
        assertFalse(ReplayRetention.pressure(KEEP,new ReplayRetention.Pressure(20,TWO_GIB)));
        assertTrue(ReplayRetention.pressure(KEEP,new ReplayRetention.Pressure(21,TWO_GIB)));
        assertTrue(ReplayRetention.pressure(KEEP,new ReplayRetention.Pressure(20,TWO_GIB+1)));
        assertTrue(ReplayRetention.eligible(view(1000,false,false,false,false),KEEP,new ReplayRetention.Pressure(20,TWO_GIB),1000+7*DAY,false));
        assertTrue(ReplayRetention.eligible(view(1000,false,false,false,false),KEEP,new ReplayRetention.Pressure(21,0),1001,false));
        assertTrue(ReplayRetention.eligible(view(1000,false,false,false,false),KEEP,new ReplayRetention.Pressure(1,TWO_GIB+1),1001,false));
    }
    @Test void ret01DefaultDeleteAfterReviewHasNoSevenDayCountOrByteTtl(){
        var huge=new ReplayRetention.Pressure(1000,100*TWO_GIB);
        assertFalse(ReplayRetention.pressure(DELETE,huge));assertFalse(ReplayRetention.eligible(view(0,false,false,false,false),DELETE,huge,365*DAY,false));
        assertTrue(ReplayRetention.eligible(view(0,true,false,false,false),DELETE,new ReplayRetention.Pressure(0,0),0,false));
    }
    @Test void ret11BackwardClockNeverTurnsFutureCreationIntoOldAge(){
        assertFalse(ReplayRetention.expired(10*DAY,3*DAY,7));assertFalse(ReplayRetention.expired(1000,0,7));
        assertFalse(ReplayRetention.eligible(view(10*DAY,false,false,false,false),KEEP,new ReplayRetention.Pressure(20,TWO_GIB),3*DAY,false));
        assertTrue(ReplayRetention.eligible(view(10*DAY,false,false,false,false),KEEP,new ReplayRetention.Pressure(21,0),3*DAY,false),"Count pressure remains a separate policy, not an invented old age");
    }
    @Test void ret02_03_07ProtectedViewsAreExcludedFromAutomaticCleanupEvenWithDeleteIntent(){
        var excessive=new ReplayRetention.Pressure(21,TWO_GIB+1);
        assertFalse(ReplayRetention.eligible(view(0,true,true,false,true),KEEP,excessive,365*DAY,false));
        assertFalse(ReplayRetention.eligible(view(0,true,false,true,true),KEEP,excessive,365*DAY,false));
        assertFalse(ReplayRetention.eligible(view(0,true,false,false,true),DELETE,excessive,365*DAY,true));
        for(var state:List.of(StorageModel.Publication.WRITING,StorageModel.Publication.RECOVERY_CANDIDATE,StorageModel.Publication.RECOVERED_PARTIAL))assertTrue(new StorageModel.Recording(new UUID(5,10),new UUID(5,11),1,0,StorageModel.Placement.TEMP,state,StorageModel.Operation.NONE,false,false,false,0,Map.of(),"QA_LITERAL_PROTECTION").automaticDeletionExcluded());
    }
    @Test void ret05StableAgeOrderUsesCreationThenCanonicalLocalViewUuid(){
        var a=view(1000,false,false,false,false);var b=new StorageModel.View(new UUID(5,2),1,1000,List.of(),List.of(),null,false,false,false,false,null,"QA_LITERAL_POLICY_ONLY");var old=view(999,false,false,false,false);
        var unordered=new ArrayList<>(List.of(b,a,old));unordered.sort(ReplayRetention.OLDEST);assertEquals(List.of(old,a,b),unordered);
    }
}
