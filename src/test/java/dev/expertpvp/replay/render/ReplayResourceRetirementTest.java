package dev.expertpvp.replay.render;

import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.playback.SceneSnapshot;
import dev.expertpvp.replay.storage.ByteBudget;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ReplayResourceRetirementTest {
    @Test void oneFailedCloseDoesNotSkipOtherHandlesOrReleaseTheirGroupReservationEarly(){
        var firstCalls=new AtomicInteger();var laterCalls=new AtomicInteger();var charged=new AtomicLong(4096);
        var group=new ReplayResourceRetirement(List.of(new ReplayResourceRetirement.Handle("injected",()->{if(firstCalls.incrementAndGet()==1)throw new IllegalStateException("close-once");}),
            new ReplayResourceRetirement.Handle("later",laterCalls::incrementAndGet)));
        if(group.attempt())charged.set(0);
        assertEquals(4096,charged.get());assertEquals(1,group.status().remaining());assertEquals(1,laterCalls.get());assertFalse(group.status().complete());
        if(group.attempt())charged.set(0);
        assertEquals(0,charged.get());assertEquals(2,firstCalls.get());assertEquals(1,laterCalls.get());assertTrue(group.status().complete());
        group.attempt();assertEquals(2,firstCalls.get());assertEquals(1,laterCalls.get());
    }
    @Test void permanentFailureIsBoundedPendingAndPreservesFirstAndSuppressedFailures(){
        var calls=new AtomicInteger();var first=new IllegalStateException("first");var second=new IllegalArgumentException("second");
        var group=new ReplayResourceRetirement(List.of(new ReplayResourceRetirement.Handle("first",()->{calls.incrementAndGet();throw first;}),
            new ReplayResourceRetirement.Handle("second",()->{throw second;})));
        for(int i=0;i<20;i++)assertFalse(group.attempt());
        assertEquals(3,calls.get());assertEquals(3,group.status().attempts());assertTrue(group.status().retryExhausted());assertEquals(2,group.status().remaining());
        assertSame(first,group.status().firstFailure());assertTrue(List.of(first.getSuppressed()).contains(second));
    }
    @Test void failedLeaseCallbackCanRetryWithoutReportingClosedOrDroppingItsByteBudget()throws Exception{
        var budget=new ByteBudget(8192);var reservation=budget.reserve(4096);var calls=new AtomicInteger();
        var scene=new SceneSnapshot(new Stamp(0,1,0),null,null,Map.of(),Map.of(),List.of(),List.of(),List.of(),0);
        var lease=new RenderSceneLease(scene,null,scene.stamp(),Map.of(),Map.of(),Map.of(),0,0,0,"0".repeat(64),null,()->{
            if(calls.incrementAndGet()==1)throw new IllegalStateException("worker admission once");reservation.close();
        });
        var group=new ReplayResourceRetirement(List.of(new ReplayResourceRetirement.Handle("leased-provider",lease)));
        assertFalse(group.attempt());assertFalse(lease.closed());assertEquals(4096,budget.used());
        assertTrue(group.attempt());assertTrue(lease.closed());assertEquals(0,budget.used());assertEquals(2,calls.get());
        lease.close();assertEquals(2,calls.get());
    }
}
