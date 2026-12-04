package dev.expertpvp.replay.capture.platform;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class EntityAdmissionTest {
    @Test void participantReserveCannotBeConsumedByNearbyCosmeticEntities(){
        var policy=new EntityAdmission<Integer>(4,2);
        assertTrue(policy.offer(1,new EntityAdmission.Candidate(false,4,100)).accepted());
        assertTrue(policy.offer(2,new EntityAdmission.Candidate(false,4,200)).accepted());
        assertFalse(policy.offer(3,new EntityAdmission.Candidate(false,4,300)).accepted());
        assertEquals(2,policy.offer(4,new EntityAdmission.Candidate(false,1,1)).evicted());
        assertTrue(policy.offer(5,new EntityAdmission.Candidate(true,0,1)).accepted());
        assertTrue(policy.offer(6,new EntityAdmission.Candidate(true,0,1)).accepted());assertEquals(4,policy.size());
        assertEquals(1,policy.offer(7,new EntityAdmission.Candidate(true,0,1)).evicted());assertEquals(4,policy.size());
    }
    @Test void ownershipRemovalAndReplacementKeepStrictCapacity(){
        var policy=new EntityAdmission<String>(1,0);
        assertTrue(policy.offer("old",new EntityAdmission.Candidate(false,3,9)).accepted());
        assertEquals("old",policy.offer("new",new EntityAdmission.Candidate(false,2,20)).evicted());
        policy.remove("new");assertEquals(0,policy.size());policy.clear();
        assertThrows(IllegalArgumentException.class,()->new EntityAdmission<>(257,16));
        assertThrows(IllegalArgumentException.class,()->new EntityAdmission.Candidate(false,1,Double.NaN));
    }
}
