package dev.expertpvp.replay.capture.platform;

import net.minecraft.util.BitStorage;
import org.junit.jupiter.api.Test;
import java.util.function.IntConsumer;
import static org.junit.jupiter.api.Assertions.*;

class PaletteDelegationTest {
    @Test void offGetAndSetAndSetDelegateExactlyOnceWithUnchangedValues(){
        assertFalse(ClientCaptureHooks.active());var storage=new Storage();storage.value=7;
        assertEquals(7,ClientCaptureHooks.storageGetAndSet(null,storage,19,12,null));
        assertEquals(1,storage.getAndSetCalls);assertEquals(0,storage.setCalls);assertEquals(19,storage.index);assertEquals(12,storage.value);
        ClientCaptureHooks.storageSet(null,storage,23,8,null);assertEquals(1,storage.getAndSetCalls);assertEquals(1,storage.setCalls);assertEquals(23,storage.index);assertEquals(8,storage.value);
    }
    @Test void originalStorageFailureIsPropagatedWithoutRetryOrReplacement(){
        var storage=new Storage();var original=new IllegalArgumentException("native-storage");storage.failure=original;
        assertSame(original,assertThrows(IllegalArgumentException.class,()->ClientCaptureHooks.storageGetAndSet(null,storage,9,3,null)));
        assertEquals(1,storage.getAndSetCalls);assertEquals(0,storage.setCalls);
        assertSame(original,assertThrows(IllegalArgumentException.class,()->ClientCaptureHooks.storageSet(null,storage,9,3,null)));
        assertEquals(1,storage.setCalls);
    }
    private static final class Storage implements BitStorage {
        int index,value,getAndSetCalls,setCalls;RuntimeException failure;
        public int getAndSet(int index,int value){getAndSetCalls++;this.index=index;if(failure!=null)throw failure;int old=this.value;this.value=value;return old;}
        public void set(int index,int value){setCalls++;this.index=index;if(failure!=null)throw failure;this.value=value;}
        public int get(int index){throw new AssertionError("OFF path must not read back storage");}
        public long[] getRaw(){throw new AssertionError();}public int getSize(){return 4096;}public int getBits(){return 4;}
        public void getAll(IntConsumer consumer){throw new AssertionError();}public void unpack(int[] target){throw new AssertionError();}public BitStorage copy(){throw new AssertionError();}
    }
}
