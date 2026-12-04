package dev.expertpvp.replay.render;

import dev.expertpvp.replay.render.resources.ReplayReloadLifecycle;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ReplayReloadLifecycleTest {
    @Test void foreignRequestInvalidatesBeforeItsOwnerCleanupCanRun(){
        var closed=new AtomicInteger();var lifecycle=new ReplayReloadLifecycle(List.of(closed::incrementAndGet),failure->fail(failure));
        long captured=lifecycle.generation();long invalidated=lifecycle.invalidate();
        assertNotEquals(captured,invalidated);assertEquals(0,closed.get());
        lifecycle.closeViews();assertEquals(1,closed.get());assertEquals(invalidated,lifecycle.generation());
    }
    @Test void failedOwnedCloseDoesNotSkipOtherViewersOrInvokeReloadAgain(){
        var order=new ArrayList<String>();var errors=new ArrayList<RuntimeException>();var failure=new IllegalStateException("injected own close");
        var lifecycle=new ReplayReloadLifecycle(List.of(()->{order.add("p0");throw failure;},()->order.add("diagnostic"),()->order.add("file-player")),errors::add);
        lifecycle.invalidate();lifecycle.closeViews();
        assertEquals(List.of("p0","diagnostic","file-player"),order);assertEquals(List.of(failure),errors);assertEquals(1,lifecycle.closeFailures());assertEquals(2,lifecycle.generation());
    }
    @Test void reportingFailureDoesNotEscapeIntoNativeReload(){
        var later=new AtomicInteger();var lifecycle=new ReplayReloadLifecycle(List.of(()->{throw new IllegalArgumentException("close");},later::incrementAndGet),failure->{throw new IllegalStateException("logger");});
        assertDoesNotThrow(()->{lifecycle.invalidate();lifecycle.closeViews();});assertEquals(1,later.get());assertEquals(1,lifecycle.closeFailures());
    }
}
