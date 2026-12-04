package dev.expertpvp.replay.storage;

import dev.expertpvp.replay.model.EprjModel.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class EprjDecodeBudgetTest {
    @Test void cumulativeChargesRejectWithoutWrappingOrMutatingAcceptedTotals()throws Exception{
        var budget=new EprjDecodeBudget(100,150);budget.charge(20,80,true);
        var failure=assertThrows(EprjException.class,()->budget.charge(1,21,false));
        assertEquals("DECODE_LIMIT",failure.code());assertEquals(80,budget.decodedBytes());assertEquals(100,budget.workBytes());
    }
    @Test void aggregateCompressionRatioRejectsManyIndividuallyBoundedFrames()throws Exception{
        var budget=new EprjDecodeBudget(20L*1024*1024,40L*1024*1024);
        for(int i=0;i<8;i++)budget.charge(1,1024*1024,true);
        var failure=assertThrows(EprjException.class,()->budget.charge(1,1024*1024,true));
        assertEquals("COMPRESSION_RATIO",failure.code());assertEquals(8L*1024*1024,budget.compressedDecodedBytes());
    }
    @Test void compressedDecodeObservesCancellationInsideInflation()throws Exception{
        byte[] frame=EprjWire.encodeFrame(new Frame(0,0,FrameType.META,true,new Meta(CodecBoundsTest.META)),true);assertEquals(1,frame[10]);
        var failure=assertThrows(EprjException.class,()->EprjWire.decodeFrame(frame,null,new EprjDecodeBudget(1024*1024,2L*1024*1024),()->true));
        assertEquals("CANCELLED",failure.code());
    }
}
