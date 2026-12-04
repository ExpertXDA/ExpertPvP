package dev.expertpvp.duel;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class NotificationOutputLevelsTest {
    @Test void sourcePeakIncludesNegativeFullScaleAndDoesNotModifySamples(){
        short[] samples={0,32767,-32768,16384};short[] original=samples.clone();var stats=NotificationOutputLevels.source(samples,1,48000);
        assertEquals(4,stats.frames());assertEquals(3,stats.nonzeroSamples());assertEquals(1,stats.peak());assertEquals(83,stats.durationUs());assertArrayEquals(original,samples);
    }
    @Test void convertedStereoLittleEndianCanBeDistinguishedFromDigitalSilence(){
        byte[] bytes={0,64,0,-64,0,0,0,0};var stats=NotificationOutputLevels.stereo48k(bytes);
        assertEquals(2,stats.frames());assertEquals(4,stats.samples());assertEquals(2,stats.nonzeroSamples());assertEquals(.5,stats.peak());assertEquals(Math.sqrt(.125),stats.rms(),1e-12);
        var silent=NotificationOutputLevels.stereo48k(new byte[8]);assertEquals(0,silent.peak());assertEquals(0,silent.nonzeroSamples());
    }
    @Test void floatDecoderProbeRetainsFinitePeakAndReportsInvalidSamples(){
        var probe=new NotificationOutputLevels.FloatProbe();probe.accept(.25f);probe.accept(-.5f);probe.accept(Float.NaN);
        var stats=probe.snapshot();assertEquals(3,stats.samples());assertEquals(1,stats.nonfinite());assertEquals(.5,stats.peak());assertEquals(Math.sqrt(.15625),stats.rms(),1e-12);
    }
}
