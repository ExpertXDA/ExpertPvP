package dev.expertpvp.replay.storage;

import dev.expertpvp.replay.model.EprjModel.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

final class CodecBoundsTest {
    static final String META="{\"gameVersion\":\"1.21.11\",\"modVersion\":\"0.3.0-alpha.1\",\"formatFeatures\":[\"payload-schema-1\"],\"dictionaryVersion\":1,\"capturePolicy\":\"CLIENT_OBSERVED_BOUNDED\",\"privacyFlags\":{\"recordChat\":false,\"recordTokens\":false,\"recordHiddenInventories\":false,\"uploadTelemetry\":false}}";
    @Test void literalZigzagExtremesAndDeterministicSignedCorpus()throws Exception{
        EprjBinary.W min=new EprjBinary.W();min.z32(Integer.MIN_VALUE);assertArrayEquals(new byte[]{-1,-1,-1,-1,15},min.array());
        EprjBinary.W minusOne=new EprjBinary.W();minusOne.z64(-1);assertArrayEquals(new byte[]{1},minusOne.array());
        Random random=new Random(0x4550524aL);
        long[] edges={Long.MIN_VALUE,-1,0,1,Long.MAX_VALUE};
        for(long value:edges){EprjBinary.W w=new EprjBinary.W();w.z64(value);EprjBinary.R r=new EprjBinary.R(w.array());assertEquals(value,r.z64());r.end();}
        for(int i=0;i<1000;i++){int n=random.nextInt();EprjBinary.W w=new EprjBinary.W();w.z32(n);assertEquals(n,new EprjBinary.R(w.array()).z32());}
    }
    @Test void unsignedOverflowOverlongAndEveryTruncatedPrefixAreRejected()throws Exception{
        assertThrows(EprjException.class,()->new EprjBinary.R(new byte[]{(byte)128,0}).v64());
        assertThrows(EprjException.class,()->new EprjBinary.R(new byte[]{-1,-1,-1,-1,16}).z32());
        byte[] unsignedMax={-1,-1,-1,-1,-1,-1,-1,-1,-1,1};
        assertThrows(EprjException.class,()->new EprjBinary.R(unsignedMax).v64());
        EprjBinary.W w=new EprjBinary.W();w.v64(Long.MAX_VALUE);byte[] bytes=w.array();
        for(int cut=0;cut<bytes.length;cut++){byte[] prefix=Arrays.copyOf(bytes,cut);assertThrows(EprjException.class,()->new EprjBinary.R(prefix).v64());}
    }
    @Test void strictUnicodeAndByteCapsRejectMalformedText()throws Exception{
        assertThrows(EprjException.class,()->new EprjBinary.W().str("\uD800",256));
        assertThrows(EprjException.class,()->new EprjBinary.W().str("я".repeat(129),256));
        assertThrows(EprjException.class,()->new EprjBinary.R(new byte[]{2,(byte)0xC0,(byte)0xAF}).str(256));
        String text="Имя😀";EprjBinary.W w=new EprjBinary.W();w.str(text,256);assertEquals(text,new EprjBinary.R(w.array()).str(256));
    }
    @Test void metaJsonGrammarUsesAsciiDigitsAndHexOnly()throws Exception{
        EprjMeta.validate(META);
        String fullwidthHex=META.replace("0.3.0-alpha.1","\\u００４１");
        String arabicDigit=META.replace("\"dictionaryVersion\":1","\"dictionaryVersion\":١");
        assertThrows(EprjException.class,()->EprjMeta.validate(fullwidthHex));
        assertThrows(EprjException.class,()->EprjMeta.validate(arabicDigit));
        assertThrows(EprjException.class,()->EprjMeta.validate(META.replace("\"modVersion\":","\"modVersion\":\"x\",\"modVersion\":")));
        EprjMeta.validate(META.replace("0.3.0-alpha.1","\\u0041"));
    }
    @Test void policyAdditionCannotWrapLongAndSharedOwnershipReleasesOnce()throws Exception{
        assertThrows(IllegalArgumentException.class,()->new EprjLimits(1024,96L*1024*1024,Long.MAX_VALUE,Long.MAX_VALUE,10));
        ByteBudget budget=new ByteBudget(100);var first=budget.reserve(40);var second=budget.account();second.grow(50);
        assertThrows(EprjException.class,()->second.grow(11));assertEquals(90,budget.used());
        first.close();first.close();second.close();second.close();assertEquals(0,budget.used());assertEquals(90,budget.peak());
    }
    @Test void decodedFrameUsesCallerAccountBeforeAllocationAndCanBeReleased()throws Exception{
        Frame frame=new Frame(0,0,FrameType.META,true,new Meta(META));byte[] bytes=EprjWire.encodeFrame(frame,true);
        ByteBudget tiny=new ByteBudget(127);try(var account=tiny.account()){assertThrows(EprjException.class,()->EprjWire.decodeFrame(bytes,account));}assertEquals(0,tiny.used());
        ByteBudget shared=new ByteBudget(1024*1024);try(var account=shared.account()){assertEquals(frame,EprjWire.decodeFrame(bytes,account));assertTrue(account.bytes()>128);assertEquals(account.bytes(),shared.used());}assertEquals(0,shared.used());
    }
    @Test void immutableBytesAndHugeOutputAdmissionDoNotExposeBackingStorage()throws Exception{
        byte[] source={1,2,3};Bytes data=new Bytes(source);source[0]=9;byte[] copy=data.array();copy[1]=9;assertEquals(1,data.at(0));assertEquals(2,data.at(1));
        Bytes excessive=new Bytes(new byte[1_048_577]);assertThrows(EprjException.class,()->new EprjBinary.W().bytes(excessive));
    }
}
