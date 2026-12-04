package dev.expertpvp.replay.render;

import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.jupiter.api.Assertions.*;

class ReplayAtlasRetirementTest {
    @Test void twoAtlasViewsAndTexturesStayChargedUntilTheFailedViewRetiresWithoutTouchingTheBorrowedSource(){
        var sourceCloses=new AtomicInteger();AutoCloseable borrowedSource=sourceCloses::incrementAndGet;
        var blocksView=new AtomicInteger();var blocksTexture=new AtomicInteger();var itemsView=new AtomicInteger();var itemsTexture=new AtomicInteger();
        var charged=new AtomicLong(18L*1024*1024);
        var retirement=new ReplayResourceRetirement(List.of(
            new ReplayResourceRetirement.Handle("blocks-view",()->{if(blocksView.incrementAndGet()==1)throw new IllegalStateException("own view close before native close");}),
            new ReplayResourceRetirement.Handle("blocks-texture",blocksTexture::incrementAndGet),
            new ReplayResourceRetirement.Handle("items-view",itemsView::incrementAndGet),
            new ReplayResourceRetirement.Handle("items-texture",itemsTexture::incrementAndGet)));
        if(retirement.attempt())charged.set(0);
        assertEquals(18L*1024*1024,charged.get());assertEquals(List.of("blocks-view"),retirement.status().pending());
        assertEquals(1,blocksTexture.get());assertEquals(1,itemsView.get());assertEquals(1,itemsTexture.get());assertEquals(0,sourceCloses.get());
        if(retirement.attempt())charged.set(0);
        assertEquals(0,charged.get());assertEquals(2,blocksView.get());assertTrue(retirement.status().complete());
        retirement.attempt();assertEquals(2,blocksView.get());assertEquals(1,blocksTexture.get());assertEquals(1,itemsView.get());assertEquals(1,itemsTexture.get());assertEquals(0,sourceCloses.get());
        assertNotNull(borrowedSource); // Native source texture and sampler are absent from the owned close group.
    }
    @Test void partiallyAllocatedAtlasStillHasOneChargedNativeTextureToRetire(){
        var textureCloses=new AtomicInteger();var charged=new AtomicLong(16L*1024*1024);
        var retirement=new ReplayResourceRetirement(List.of(new ReplayResourceRetirement.Handle("atlas-texture-before-view-creation-failure",textureCloses::incrementAndGet)));
        assertEquals(16L*1024*1024,charged.get());if(retirement.attempt())charged.set(0);
        assertEquals(0,charged.get());assertEquals(1,textureCloses.get());retirement.attempt();assertEquals(1,textureCloses.get());
    }
}
