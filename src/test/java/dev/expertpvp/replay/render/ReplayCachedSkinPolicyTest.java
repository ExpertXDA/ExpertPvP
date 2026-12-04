package dev.expertpvp.replay.render;

import dev.expertpvp.replay.render.resources.ReplayCachedSkinResources;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Literal policy tests, never presented as real native cache-hit or HTTP evidence. */
class ReplayCachedSkinPolicyTest {
    private static final String KEY="minecraft:skins/0123456789abcdef0123456789abcdef01234567";
    @Test void literalRegisteredDownloadedIdentityPreservesSlimWithoutAnyUrl(){
        assertEquals(new NativeReplayActors.CachedSkin(KEY,true),ReplayCachedSkinResources.selector(KEY,true,true,true).orElseThrow());
    }
    @Test void pendingUnregisteredOrDefaultValuesDoNotBecomeClaimedRealCacheHits(){
        assertTrue(ReplayCachedSkinResources.selector(KEY,true,false,false).isEmpty());
        assertTrue(ReplayCachedSkinResources.selector(KEY,false,true,false).isEmpty());
        assertTrue(ReplayCachedSkinResources.selector("minecraft:textures/entity/player/wide/steve.png",true,true,false).isEmpty());
    }
    @Test void foreignSupplierIsRejectedWithoutInvokingItsPotentialWork(){
        var calls=new AtomicInteger();Supplier<Object> foreign=()->{calls.incrementAndGet();throw new IllegalStateException("must not run");};
        assertFalse(ReplayCachedSkinResources.trustedExistingLookup(foreign));assertFalse(ReplayCachedSkinResources.trustedExistingLookup(null));assertEquals(0,calls.get());
    }
    @Test void externalUrlsMalformedHashesAndPathsAreNotTextureCacheIdentities(){
        for(String bad:new String[]{"https://skin.invalid/x.png","minecraft:skins/../secret","minecraft:skins/abc","other:skins/0123456789abcdef0123456789abcdef01234567"})assertTrue(ReplayCachedSkinResources.selector(bad,true,true,false).isEmpty());
    }
}
