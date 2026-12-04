package dev.expertpvp.duel;

import dev.expertpvp.core.ExpertPvPClient;
import net.minecraft.client.sounds.JOrbisAudioStream;
import net.minecraft.server.packs.resources.Resource;
import javax.sound.sampled.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** A dedicated OS output line: no Minecraft master, category, focus or HUD-volume multiplier. */
public final class IndependentNotificationAudio {
    private static final AudioFormat FORMAT=new AudioFormat(48000,16,2,true,false);
    private static final AtomicLong generation=new AtomicLong();
    private static final ThreadPoolExecutor worker=new ThreadPoolExecutor(1,1,0,TimeUnit.MILLISECONDS,new ArrayBlockingQueue<>(1),r->{
        var t=new Thread(r,"ExpertPvP notification audio");t.setDaemon(true);return t;
    });
    private static volatile SourceDataLine active;
    public record ControlDiagnostic(boolean supported,String kind,Double value,Double minimum,Double maximum,String units,Boolean enabled,String error){}
    public record LineDiagnostic(String lineClass,String lineInfo,String format,int bufferBytes,int availableBytes,long framePosition,
                                 long microsecondPosition,float reportedLevel,boolean open,boolean running,boolean active,Map<String,ControlDiagnostic> controls){public LineDiagnostic{controls=Map.copyOf(controls);}}
    public record OutputDiagnostic(long token,String stage,float pitch,float volume,long queuedNanos,long finishedNanos,
                                   NotificationOutputLevels.FloatLevel decodedFloat,NotificationOutputLevels.PcmLevel sourcePcm,
                                   NotificationOutputLevels.PcmLevel output48k,long requestedBytes,long writtenBytes,
                                   LineDiagnostic beforeWrite,LineDiagnostic afterDrain,List<String> callbackStatuses,
                                   String playbackError,String diagnosticError){public OutputDiagnostic{callbackStatuses=List.copyOf(callbackStatuses);}}
    private static volatile OutputDiagnostic latest=new OutputDiagnostic(0,"IDLE",1,1,0,0,null,null,null,0,0,null,null,List.of(),"","");
    public static OutputDiagnostic latestOutputDiagnostic(){return latest;}
    private static final class Probe {
        final long token,queuedNanos=System.nanoTime();final float pitch,volume;
        final NotificationOutputLevels.FloatProbe floats=new NotificationOutputLevels.FloatProbe();
        final List<String> callbacks=new ArrayList<>(3);
        String stage="QUEUED",error="",diagnosticError="";long finishedNanos,requested,written;
        NotificationOutputLevels.PcmLevel source,output;LineDiagnostic before,after;
        Probe(long token,float pitch,float volume){this.token=token;this.pitch=pitch;this.volume=volume;}
        void publish(){
            try{OutputDiagnostic value=new OutputDiagnostic(token,stage,pitch,volume,queuedNanos,finishedNanos,floats.snapshot(),source,output,requested,written,before,after,callbacks,error,diagnosticError);
                synchronized(IndependentNotificationAudio.class){if(token>=latest.token())latest=value;}
            }catch(RuntimeException ignored){/* Diagnostics must not change the audio result. */}
        }
        void callback(String status){if(callbacks.size()<8)callbacks.add(status);stage=status;publish();}
        void issue(RuntimeException failure){diagnosticError=trim(failure.toString(),1024);}
        void levels(short[] samples,int channels,float rate,byte[] pcm){try{source=NotificationOutputLevels.source(samples,channels,rate);output=NotificationOutputLevels.stereo48k(pcm);requested=pcm.length;publish();}catch(RuntimeException failure){issue(failure);}}
        void line(SourceDataLine line,boolean drained){try{if(drained)after=inspect(line);else before=inspect(line);publish();}catch(RuntimeException failure){issue(failure);}}
    }
    private static String trim(String text,int max){return text.length()<=max?text:text.substring(0,max);}
    private static ControlDiagnostic control(SourceDataLine line,Control.Type type){
        try{
            if(!line.isControlSupported(type))return new ControlDiagnostic(false,type.toString(),null,null,null,"",null,"");
            Control control=line.getControl(type);
            if(control instanceof FloatControl value)return new ControlDiagnostic(true,type.toString(),(double)value.getValue(),(double)value.getMinimum(),(double)value.getMaximum(),value.getUnits(),null,"");
            if(control instanceof BooleanControl value)return new ControlDiagnostic(true,type.toString(),null,null,null,"",value.getValue(),"");
            return new ControlDiagnostic(true,type.toString(),null,null,null,"",null,"Unsupported readonly control shape");
        }catch(RuntimeException failure){return new ControlDiagnostic(false,type.toString(),null,null,null,"",null,trim(failure.toString(),1024));}
    }
    private static LineDiagnostic inspect(SourceDataLine line){
        Map<String,ControlDiagnostic> controls=new LinkedHashMap<>();controls.put("MASTER_GAIN",control(line,FloatControl.Type.MASTER_GAIN));controls.put("VOLUME",control(line,FloatControl.Type.VOLUME));controls.put("MUTE",control(line,BooleanControl.Type.MUTE));
        return new LineDiagnostic(line.getClass().getName(),trim(line.getLineInfo().toString(),1024),line.getFormat().toString(),line.getBufferSize(),line.available(),line.getLongFramePosition(),line.getMicrosecondPosition(),line.getLevel(),line.isOpen(),line.isRunning(),line.isActive(),controls);
    }
    private IndependentNotificationAudio(){ }
    public static synchronized void play(Resource resource,float pitch,float volume,Consumer<String> result){
        long token=generation.incrementAndGet();
        Runnable stale=worker.getQueue().poll();if(stale instanceof Request old){old.probe.callback("CANCELLED");old.result.accept("CANCELLED");}
        Probe probe=new Probe(token,pitch,volume);probe.callback("QUEUED");
        result.accept("QUEUED");
        try{worker.execute(new Request(resource,pitch,volume,token,result,probe));}
        catch(RejectedExecutionException ex){probe.error=ex.toString();probe.callback("UNAVAILABLE");result.accept("UNAVAILABLE");}
    }
    private record Request(Resource resource,float pitch,float volume,long token,Consumer<String> result,Probe probe) implements Runnable {
        @Override public void run(){
            if(token!=generation.get()){probe.callback("CANCELLED");result.accept("CANCELLED");return;}
            try(var stream=new JOrbisAudioStream(resource.open())){
                var format=stream.getFormat();int channels=format.getChannels();
                if(channels<1||channels>2)throw new IllegalArgumentException("Only mono/stereo notification audio is supported");
                var samples=new it.unimi.dsi.fastutil.shorts.ShortArrayList(32768);
                while(stream.readChunk(value->{
                    if(samples.size()>=960_000*channels)throw new IllegalArgumentException("Notification audio exceeds budget");
                    probe.floats.accept(value);
                    samples.add((short)Math.clamp(Math.round(value*32767),-32768,32767));
                })){if(token!=generation.get()){probe.callback("CANCELLED");result.accept("CANCELLED");return;}}
                short[] decoded=samples.toShortArray();byte[] pcm=NotificationPcm.convert(decoded,channels,format.getSampleRate(),pitch,volume);
                probe.levels(decoded,channels,format.getSampleRate(),pcm);
                if(token!=generation.get()){probe.callback("CANCELLED");result.accept("CANCELLED");return;}
                try(SourceDataLine line=AudioSystem.getSourceDataLine(FORMAT)){
                    active=line;line.open(FORMAT,16384);line.start();probe.line(line,false);probe.callback("STARTED");result.accept("STARTED");
                    for(int at=0;at<pcm.length&&token==generation.get();){
                        int written=line.write(pcm,at,Math.min(2048,pcm.length-at));
                        if(written<=0)throw new IllegalStateException("Notification output stalled");at+=written;probe.written+=written;
                    }
                    if(token==generation.get()){line.drain();probe.stage="DRAINED";}else{line.flush();probe.stage="FLUSHED_CANCELLED";}
                    probe.line(line,true);
                    line.stop();
                    probe.stage=token==generation.get()?"COMPLETED":"CANCELLED_AFTER_WRITE";probe.finishedNanos=System.nanoTime();probe.publish();
                }finally{active=null;}
            }catch(Exception ex){
                probe.error=trim(ex.toString(),2048);probe.finishedNanos=System.nanoTime();probe.callback("UNAVAILABLE");
                result.accept("UNAVAILABLE");ExpertPvPClient.LOGGER.warn("Independent notification audio: {}",ex.toString());
            }
        }
    }
    public static void close(){
        generation.incrementAndGet();worker.shutdownNow();SourceDataLine line=active;if(line!=null){line.stop();line.close();}
    }
}
