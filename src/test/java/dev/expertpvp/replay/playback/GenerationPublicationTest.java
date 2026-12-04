package dev.expertpvp.replay.playback;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class GenerationPublicationTest {
    @Test void lateSeekAndPostCloseJobsCannotPublish(){
        var gate=new GenerationPublication<String>();long first=gate.begin(),second=gate.begin();
        assertTrue(gate.publish(second,"new scene"));assertFalse(gate.publish(first,"stale scene"));
        assertEquals("new scene",gate.current().orElseThrow().value());
        gate.close();gate.close();assertFalse(gate.publish(second,"late scene"));assertTrue(gate.current().isEmpty());
        assertThrows(IllegalStateException.class,gate::begin);
    }
}
