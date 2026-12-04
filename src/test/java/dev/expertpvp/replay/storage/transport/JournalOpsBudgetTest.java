package dev.expertpvp.replay.storage.transport;

import dev.expertpvp.replay.storage.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.*;
import java.nio.file.*;
import java.util.UUID;
import static dev.expertpvp.replay.storage.transport.TransportModel.*;
import static org.junit.jupiter.api.Assertions.*;

class JournalOpsBudgetTest {
    @TempDir Path temp;
    @Test void inspectionUsesInitialScanAndSharesItsCumulativeBudget()throws Exception{
        UUID recording=UUID.randomUUID();Path journal=TransportFixture.journal(temp.resolve("source"),recording);long[] totals=decodeTotals(journal);
        var decodeBudget=new EprjDecodeBudget(totals[0],totals[1]);var memory=new ByteBudget(EprjLimits.DEFAULT.managedBytes());
        var source=new JournalOps.Source(journal,0,Files.size(journal),JournalMode.COMPLETE,null);
        var checked=JournalOps.inspect(source,TransportLimits.DEFAULT,memory,decodeBudget,new byte[65536],Cancellation.NONE);
        assertEquals(totals[0],decodeBudget.decodedBytes());assertEquals(totals[1],decodeBudget.workBytes());
        assertEquals(recording,checked.info().recordingId());assertTrue(checked.info().sourceMatchIds().contains(TransportFixture.SOURCE));assertNotNull(checked.footer());
        var failure=assertThrows(EprjException.class,()->JournalOps.inspect(source,TransportLimits.DEFAULT,memory,decodeBudget,new byte[65536],Cancellation.NONE));
        assertEquals("DECODE_LIMIT",failure.code());assertEquals(0,memory.used());
    }
    private static long[] decodeTotals(Path path)throws Exception{
        byte[] bytes=Files.readAllBytes(path);long decoded=0,work=0;int offset=64;
        while(offset<bytes.length){var header=ByteBuffer.wrap(bytes,offset,32).order(ByteOrder.LITTLE_ENDIAN);int stored=header.getInt(),plain=header.getInt();header.getShort();int codec=header.get()&255;decoded=Math.addExact(decoded,plain);work=Math.addExact(work,codec==1?Math.addExact(stored,plain):plain);offset=Math.addExact(offset,32+stored);}
        assertEquals(bytes.length,offset);return new long[]{decoded,work};
    }
}
