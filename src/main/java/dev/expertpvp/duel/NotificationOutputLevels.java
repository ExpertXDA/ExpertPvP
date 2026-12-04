package dev.expertpvp.duel;

/** Allocation-bounded read-only PCM inspection; never scales or modifies playback samples. */
public final class NotificationOutputLevels {
    public record FloatLevel(long samples,long nonfinite,double peak,double rms){}
    public record PcmLevel(int channels,float sampleRate,long frames,long samples,long nonzeroSamples,double peak,double rms,long durationUs){}
    public static final class FloatProbe {
        private long samples,nonfinite,finite;
        private double peak,squares;
        public void accept(float value){samples++;if(!Float.isFinite(value)){nonfinite++;return;}finite++;double sample=value;peak=Math.max(peak,Math.abs(sample));squares+=sample*sample;}
        public FloatLevel snapshot(){return new FloatLevel(samples,nonfinite,peak,finite==0?0:Math.sqrt(squares/finite));}
    }
    private NotificationOutputLevels(){}
    public static PcmLevel source(short[] samples,int channels,float sampleRate){
        if(channels<1||channels>2||!Float.isFinite(sampleRate)||sampleRate<=0||samples.length%channels!=0)throw new IllegalArgumentException("Source PCM shape");
        double peak=0,squares=0;long nonzero=0;
        for(short value:samples){int sample=value;peak=Math.max(peak,Math.abs(sample)/32768.0);double f=sample/32768.0;squares+=f*f;if(sample!=0)nonzero++;}
        long frames=samples.length/channels;return new PcmLevel(channels,sampleRate,frames,samples.length,nonzero,peak,samples.length==0?0:Math.sqrt(squares/samples.length),Math.round(frames*1_000_000.0/sampleRate));
    }
    public static PcmLevel stereo48k(byte[] pcm){
        if(pcm.length%4!=0)throw new IllegalArgumentException("Stereo16 PCM frame alignment");
        double peak=0,squares=0;long nonzero=0;
        for(int at=0;at<pcm.length;at+=2){int sample=(short)((pcm[at]&255)|(pcm[at+1]&255)<<8);double f=sample/32768.0;peak=Math.max(peak,Math.abs(f));squares+=f*f;if(sample!=0)nonzero++;}
        long samples=pcm.length/2,frames=pcm.length/4;return new PcmLevel(2,48000,frames,samples,nonzero,peak,samples==0?0:Math.sqrt(squares/samples),Math.round(frames*1_000_000.0/48000));
    }
}
