package dev.expertpvp.replay.storage.library;

import dev.expertpvp.modules.ModuleSettings;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static dev.expertpvp.replay.storage.library.StorageModel.*;

class ReplayRetentionTest {
    private static final long DAY=86_400_000L;
    private static final ReplayRetention.Policy DEFAULT=new ReplayRetention.Policy(ModuleSettings.Retention.DELETE_AFTER_REVIEW,7,20,2L*1024*1024*1024);
    private static final ReplayRetention.Policy KEEP=new ReplayRetention.Policy(ModuleSettings.Retention.KEEP_TEMP,7,20,2L*1024*1024*1024);
    private static View view(long created,boolean reviewed,boolean saved,boolean pinned,boolean deletion) {
        return new View(UUID.randomUUID(),1,created,List.of(),List.of(),null,reviewed,saved,pinned,deletion,null,"");
    }
    @Test void defaultDoesNotInventTtlOrCountExpiryForUnreviewedMatches() {
        assertFalse(ReplayRetention.eligible(view(0,false,false,false,false),DEFAULT,new ReplayRetention.Pressure(21,Long.MAX_VALUE),3650*DAY,false));
        assertFalse(ReplayRetention.pressure(DEFAULT,new ReplayRetention.Pressure(1000,Long.MAX_VALUE)));
    }
    @Test void genuineReviewDismissAllowsDefaultCleanupButChildReviewLeaseStillProtects() {
        var closed=view(0,true,false,false,false);
        assertTrue(ReplayRetention.eligible(closed,DEFAULT,new ReplayRetention.Pressure(1,10),1,false));
        assertFalse(ReplayRetention.eligible(closed,DEFAULT,new ReplayRetention.Pressure(1,10),1,true));
    }
    @Test void ageCountAndBytesAreIndependentJointKeepTempConstraints() {
        var recent=view(10*DAY,false,false,false,false);var pressure=new ReplayRetention.Pressure(20,KEEP.bytes());
        assertFalse(ReplayRetention.eligible(recent,KEEP,pressure,10*DAY,false));
        assertTrue(ReplayRetention.eligible(recent,KEEP,new ReplayRetention.Pressure(21,0),10*DAY,false));
        assertTrue(ReplayRetention.eligible(recent,KEEP,new ReplayRetention.Pressure(1,KEEP.bytes()+1),10*DAY,false));
        assertTrue(ReplayRetention.eligible(view(0,false,false,false,false),KEEP,pressure,7*DAY,false));
    }
    @Test void wallClockRollbackCannotAgeFutureEntriesButDoesNotDefeatCountQuota() {
        var future=view(20*DAY,false,false,false,false);
        assertFalse(ReplayRetention.expired(20*DAY,DAY,7));
        assertFalse(ReplayRetention.eligible(future,KEEP,new ReplayRetention.Pressure(1,0),DAY,false));
        assertTrue(ReplayRetention.eligible(future,KEEP,new ReplayRetention.Pressure(21,0),DAY,false));
        assertFalse(ReplayRetention.expired(0,7*DAY-1,7));
        assertTrue(ReplayRetention.expired(0,7*DAY,7));
        assertTrue(ReplayRetention.expired(0,Long.MAX_VALUE,3650));
    }
    @Test void savedAndPinnedViewsSurviveAllAutomaticPressureAndStaleDeleteIntents() {
        for(var mode:List.of(DEFAULT,KEEP))for(var protectedView:List.of(view(0,true,true,false,true),view(0,true,false,true,true)))
            assertFalse(ReplayRetention.eligible(protectedView,mode,new ReplayRetention.Pressure(10000,Long.MAX_VALUE),Long.MAX_VALUE,false));
    }
    @Test void physicalProtectionIsSeparateFromReadinessAndLogicalMatchCount() {
        UUID id=UUID.randomUUID();
        var pending=new Recording(id,id,1,0,Placement.TEMP,Publication.READY,Operation.SAVE_PENDING_MOVE,true,false,true,0,Map.of(),"");
        assertTrue(pending.automaticDeletionExcluded());
        assertThrows(IllegalArgumentException.class,()->new Recording(id,id,1,0,Placement.TEMP,Publication.READY,Operation.SAVE_PENDING_MOVE,false,false,false,0,Map.of(),""));
        assertThrows(IllegalArgumentException.class,()->new View(id,1,0,List.of(id,id),List.of(),null,false,false,false,false,null,""));
        assertEquals(id+".eprj.part",Role.PART.fileName(id));
    }
}
