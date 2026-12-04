package dev.expertpvp.replay.playback;

import org.junit.jupiter.api.Test;
import java.util.Arrays;
import static org.junit.jupiter.api.Assertions.*;

class SectionCellsTest {
    @Test void unknownAirAndCopyOnWriteRemainDistinct(){
        SectionCells unknown=SectionCells.unknown(),air=SectionCells.filled(1),changed=air.change(17,1,65535);
        assertFalse(unknown.knownAt(0));assertTrue(air.knownAt(0));assertEquals(0,unknown.stateAt(0));
        assertEquals(1,air.stateAt(17));assertEquals(65535,changed.stateAt(17));assertSame(air,air.change(17,1,1));
        int[] copy=changed.copyStateIds();copy[17]=9;assertEquals(65535,changed.stateAt(17));
        assertThrows(IllegalArgumentException.class,()->changed.change(17,1,2));
        assertThrows(IllegalArgumentException.class,()->air.stateAt(4096));
        assertThrows(IllegalArgumentException.class,()->SectionCells.copyOf(new int[8192]));
    }
    @Test void packedEntriesCrossBytesAndKnownMaskIsChecked(){
        int[] palette={0,1,2,3,4,5,6};int bits=3;byte[] packed=new byte[1536],known=new byte[512];
        for(int i=0;i<4096;i++){
            int value=i%palette.length;
            for(int bit=0;bit<bits;bit++)if((value&(1<<bit))!=0){int at=i*bits+bit;packed[at>>>3]|=(byte)(1<<(at&7));}
            if(value!=0)known[i>>>3]|=(byte)(1<<(i&7));
        }
        var page=SectionCells.unpack(palette,bits,packed,known);
        for(int i=0;i<4096;i++)assertEquals(i%palette.length,page.stateAt(i));
        assertArrayEquals(known,page.knownMask());
        known[0]|=1;assertThrows(IllegalArgumentException.class,()->SectionCells.unpack(palette,bits,packed,known));
    }
    @Test void singletonAndMalformedPaletteAreBounded(){
        byte[] full=new byte[512];Arrays.fill(full,(byte)255);
        assertEquals(SectionCells.filled(1),SectionCells.unpack(new int[]{1},0,new byte[0],full));
        assertThrows(IllegalArgumentException.class,()->SectionCells.unpack(new int[]{1},1,new byte[512],full));
        assertThrows(IllegalArgumentException.class,()->SectionCells.unpack(new int[]{1,65536},1,new byte[512],full));
    }
}
