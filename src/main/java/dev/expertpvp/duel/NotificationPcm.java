package dev.expertpvp.duel;

/** Notification-only software gain and pitch, with linked stereo frame interpolation. */
public final class NotificationPcm {
    private NotificationPcm(){ }
    public static byte[] convert(short[] input,int channels,float rate,float pitch,float volume){
        if(channels<1||channels>2||rate<8000||rate>192000||input.length%channels!=0)throw new IllegalArgumentException("Unsupported notification PCM");
        if(!Float.isFinite(pitch)||!Float.isFinite(volume))throw new IllegalArgumentException("Nonfinite notification setting");
        int frames=input.length/channels;
        if(frames==0)return new byte[0];
        double step=rate/48000.0*Math.clamp(pitch,.65f,1.5f);
        int count=(int)Math.ceil(frames/step);if(count>480_000)throw new IllegalArgumentException("Notification exceeds ten seconds");
        byte[] out=new byte[count*4];float gain=Math.clamp(volume,0,1);
        for(int i=0;i<count;i++){
            double at=Math.min(frames-1,i*step);int a=(int)at,b=Math.min(a+1,frames-1);double mix=at-a;
            for(int ch=0;ch<2;ch++){
                int c=Math.min(ch,channels-1);int sample=(int)Math.round((input[a*channels+c]*(1-mix)+input[b*channels+c]*mix)*gain);
                int offset=i*4+ch*2;out[offset]=(byte)sample;out[offset+1]=(byte)(sample>>8);
            }
        }
        return out;
    }
}
