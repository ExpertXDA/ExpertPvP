package dev.expertpvp.replay.render;

import org.junit.jupiter.api.Test;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class PreparedMaterialBindingsTest {
    @Test void coldNativeResourceIsResolvedBeforePassAndDrawNeverInvokesTheLoader(){
        var inPass=new AtomicBoolean();var loads=new AtomicInteger();
        var bindings=new PreparedMaterialBindings<String>(4,"missing");
        String key="minecraft:textures/entity/player/wide/steve.png";
        bindings.prepare(key,path->{assertFalse(inPass.get(),"Native upload is forbidden in a render pass");loads.incrementAndGet();return "uploaded:"+path;});
        bindings.prepare(key,path->{throw new AssertionError("Duplicate material must not upload again");});
        bindings.seal();inPass.set(true);
        assertEquals("uploaded:"+key,bindings.texture(key));assertEquals(1,loads.get());
        assertThrows(IllegalStateException.class,()->bindings.prepare("other",path->{throw new AssertionError("Late resolution");}));
    }
    @Test void boundedOverflowUsesAlreadyPreparedFallbackWithoutInvokingResourceLoader(){
        var bindings=new PreparedMaterialBindings<String>(1,"missing");bindings.prepare("a",key->"A");
        bindings.prepare("b",key->{throw new AssertionError("Over-cap native texture allocation");});
        bindings.seal();assertEquals("A",bindings.texture("a"));assertEquals("missing",bindings.texture("b"));assertTrue(bindings.limited());assertEquals(1,bindings.size());
    }
    @Test void failedPreparationCannotPublishNullOrTurnDrawIntoLazyResolution(){
        var bindings=new PreparedMaterialBindings<String>(1,"missing");
        assertThrows(IllegalStateException.class,()->bindings.texture("cold"));
        assertThrows(NullPointerException.class,()->bindings.prepare("cold",key->null));assertEquals(0,bindings.size());
        bindings.prepare("cold",key->"ready");bindings.seal();assertEquals("ready",bindings.texture("cold"));
    }
}
