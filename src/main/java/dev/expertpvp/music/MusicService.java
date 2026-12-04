package dev.expertpvp.music;

import dev.expertpvp.i18n.UiText;
import dev.expertpvp.music.bridge.MusicBridgeSupervisor;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

/** OS-only player. All IPC, extraction, image decoding and waits belong to this worker. */
public final class MusicService implements AutoCloseable {
    public record Source(String id,long generation,String app,String state){public String key(){return id+":"+generation;}public String label(){String lower=app.toLowerCase(Locale.ROOT);return lower.contains("yandex")?UiText.tr("expertpvp.ui.yandex_music_c3995981"):lower.contains("spotify")?"Spotify":lower.contains("chrome")?"Chrome":lower.contains("opera")?"Opera":lower.contains("edge")?"Edge":app;}}
    public record Track(Source source,String title,String artist,String album,String state,double position,double duration,double rate,long updatedUtc100ns,long receivedNanos,Map<String,Object> caps,String repeat,Boolean shuffle,byte[] cover,String artworkKey){
        public String key(){return source.key()+":"+title+":"+artist;}
        public boolean can(String action){return Boolean.TRUE.equals(caps.get(action));}
        public double current(){double elapsed=state.equals("Playing")?(System.nanoTime()-receivedNanos)/1e9*rate:0;return Math.clamp(position+elapsed,0,Math.max(0,duration));}
    }
    public record View(List<Source> sources,Track track,String status,boolean enabled){ }
    private record Command(String key,String action,Map<String,Object> args){}
    private volatile View view=new View(List.of(),null,UiText.tr("expertpvp.ui.disabled_20494f41"),false);
    private volatile MusicBridgeSupervisor bridge;
    private ScheduledExecutorService worker;
    private ScheduledExecutorService retiring;
    private MusicBridgeSupervisor retiringBridge;
    private volatile String selection="";
    private volatile String preferredApp="";private String coverKey="";private byte[] cover;
    private volatile long selectionRevision;
    private final ArrayBlockingQueue<Command> commands=new ArrayBlockingQueue<>(8);
    private long epoch;private boolean closed,watching;
    public View view(){return view;}
    public synchronized void select(String key){preferredApp=view.sources().stream().filter(s->s.key().equals(key)).map(Source::app).findFirst().orElse(preferredApp);++selectionRevision;selection=key;commands.clear();view=new View(view.sources(),null,UiText.tr("expertpvp.ui.switching_source_847be6ed"),view.enabled());lastRead=0;}
    public void command(String action,Map<String,Object> args){Track track=view.track();if(track!=null&&track.source().key().equals(selection)&&track.can(action))commands.offer(new Command(track.key(),action,Map.copyOf(args)));}
    public void command(String action){command(action,Map.of());}
    public synchronized void tick(boolean enabled){
        if(closed)return;
        if(!enabled){stop();return;}
        if(worker!=null)return;
        if(retiring!=null&&!retiring.isTerminated()||retiringBridge!=null&&(retiringBridge.diagnostics().childAlive()||retiringBridge.diagnostics().ownedThreads()>0))return;
        retiring=null;retiringBridge=null;
        if(!System.getProperty("os.name","").startsWith("Windows")||!Set.of("amd64","x86_64").contains(System.getProperty("os.arch",""))){view=new View(List.of(),null,UiText.tr("expertpvp.ui.windows_x64_is_currently_required_34a973e1"),false);return;}
        long token=++epoch;view=new View(List.of(),null,UiText.tr("expertpvp.ui.connecting_to_windows_2b2508ec"),true);
        worker=Executors.newSingleThreadScheduledExecutor(r->{Thread t=new Thread(r,"expertmusic-controller");t.setDaemon(true);return t;});
        worker.scheduleWithFixedDelay(()->update(token),0,250,TimeUnit.MILLISECONDS);
    }
    private synchronized boolean active(long token){return epoch==token&&!closed&&worker!=null;}
    private void publish(long token,View next){synchronized(this){if(active(token))view=next;}}
    private void update(long token){
        try{
            if(!active(token))return;
            MusicBridgeSupervisor b=bridge;
            if(b==null){Path directory=net.fabricmc.loader.api.FabricLoader.getInstance().getConfigDir().resolve("expertpvp/native");var launcher=WindowsMusicHelper.bundled(directory);b=new MusicBridgeSupervisor(List.of(directory.resolve("ExpertMusicGsmtc.exe").toAbsolutePath().toString(),"--allow-controls"),MusicBridgeSupervisor.Limits.DEFAULT,true,launcher);synchronized(this){if(!active(token))return;bridge=b;}b.enable();}
            if(!b.ready()){publish(token,new View(List.of(),null,b.diagnostics().state().equals("FAILED_CLEAN")?UiText.tr("expertpvp.ui.could_not_start_media_sessions_disable_and_enable_th_09c05a69"):UiText.tr("expertpvp.ui.connecting_to_windows_2b2508ec"),true));return;}
            if(!watching){request(b,"watch",Map.of("enabled",true),false);watching=true;}
            // Events coalesce; a slow discovery fallback covers publishers that omit notifications.
            boolean dirty=!b.pollEvents().isEmpty();
            if(!dirty&&commands.isEmpty()&&System.nanoTime()-lastRead<2_000_000_000L)return;
            lastRead=System.nanoTime();
            long revision=selectionRevision;
            Map<String,Object> result=request(b,"list",Map.of(),false);
            List<Source> sources=new ArrayList<>();for(Object obj:list(result.get("sessions"))){Map<String,Object> row=map(obj);sources.add(new Source(text(row,"session"),number(row.get("generation")),text(row,"sourceAppId"),text(row,"playbackStatus")));}
            Source selected=null;for(Source source:sources)if(source.key().equals(selection))selected=source;
            if(selected==null){String wanted=preferredApp;List<Source> candidates=sources.stream().filter(s->wanted.isEmpty()||s.app().equals(wanted)).toList();if(candidates.size()==1){selected=candidates.getFirst();}else if(wanted.isEmpty()&&!sources.isEmpty()){selected=sources.getFirst();}}
            synchronized(this){if(revision!=selectionRevision)return;if(selected!=null)selection=selected.key();}
            if(selected==null){commands.clear();publish(token,new View(List.copyOf(sources),null,sources.isEmpty()?UiText.tr("expertpvp.ui.open_a_player_and_play_a_track_7b29c031"):UiText.tr("expertpvp.ui.choose_a_source_6bc2b4c6"),true));return;}
            b.selectSession(selected.id(),selected.generation());
            Map<String,Object> snap=map(list(request(b,"snapshot",Map.of("thumbnail",true),true).get("sessions")).getFirst());
            if(Boolean.TRUE.equals(snap.get("stale")))return;
            Map<String,Object> timeline=map(snap.get("timeline")),art=map(snap.get("thumbnail"));String key=selected.key()+":"+text(art,"bytesFingerprint");
            if(!key.equals(coverKey)){coverKey=key;cover=decodeCover(art);}
            double duration=Boolean.TRUE.equals(timeline.get("durationKnown"))?(number(timeline.get("end100ns"))-number(timeline.get("start100ns")))/1e7:0;
            double position=(number(timeline.get("position100ns"))-number(timeline.get("start100ns")))/1e7;
            long anchor=number(timeline.get("lastUpdatedUtc100ns"));String state=text(snap,"playbackStatus");double rate=decimal(snap.get("playbackRate"),1);
            if(state.equals("Playing")&&anchor>0){double age=(Instant.now().toEpochMilli()/1000d+11644473600d-anchor/1e7);if(age>=0&&age<86400)position+=age*rate;}
            Track track=new Track(selected,text(snap,"title"),text(snap,"artist"),text(snap,"album"),state,Math.clamp(position,0,Math.max(0,duration)),duration,rate,anchor,System.nanoTime(),Map.copyOf(map(snap.get("capabilities"))),text(snap,"repeat"),snap.get("shuffle") instanceof Boolean v?v:null,cover,coverKey);
            String notice="";Command command=commands.poll();if(command!=null&&command.key().equals(track.key())&&selected.key().equals(selection)&&track.can(command.action())){Map<String,Object> args=new HashMap<>(command.args());if(command.action().equals("seek")){long target=number(args.get("position100ns"));long start=number(timeline.get("start100ns"));args.put("position100ns",Long.toString(Math.addExact(target,start)));}args.put("action",command.action());Map<String,Object> ack=request(b,"command",args,true);notice=Boolean.TRUE.equals(ack.get("accepted"))?UiText.tr("expertpvp.ui.command_sent_52aa9d62"):UiText.tr("expertpvp.ui.player_rejected_the_command_f1970dd6");lastRead=0;}
            synchronized(this){if(revision==selectionRevision&&active(token)){preferredApp=selected.app();view=new View(List.copyOf(sources),track,notice,true);}}
        }catch(Exception error){if(active(token)){commands.clear();publish(token,new View(view.sources(),null,UiText.tr("expertpvp.ui.source_is_updating_or_unavailable_6618c7c4"),true));lastRead=0;}}
    }
    private volatile long lastRead;
    private static Map<String,Object> request(MusicBridgeSupervisor bridge,String op,Map<String,Object> args,boolean scoped)throws Exception{
        var ticket=bridge.request(op,args,scoped);long deadline=System.nanoTime()+3_500_000_000L;
        while(System.nanoTime()<deadline){var answer=ticket.poll();if(answer.isPresent()){var outcome=answer.get();if(!outcome.successful())throw new java.io.IOException("MEDIA_REQUEST_FAILED");return map(outcome.envelope().get("result"));}Thread.sleep(5);}
        ticket.cancel();throw new java.io.IOException("MEDIA_TIMEOUT");
    }
    private static byte[] decodeCover(Map<String,Object> art){try{String encoded=text(art,"base64");if(encoded.isEmpty()||encoded.length()>180000||number(art.get("width"))*number(art.get("height"))>4194304)return null;byte[] bytes=Base64.getDecoder().decode(encoded);var image=javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(bytes));if(image==null)return null;var small=new java.awt.image.BufferedImage(96,96,java.awt.image.BufferedImage.TYPE_INT_ARGB);var g=small.createGraphics();try{g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION,java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR);g.drawImage(image,0,0,96,96,null);}finally{g.dispose();image.flush();}var out=new java.io.ByteArrayOutputStream();javax.imageio.ImageIO.write(small,"PNG",out);small.flush();return out.toByteArray();}catch(Exception ignored){return null;}}
    private synchronized void stop(){if(worker==null)return;++epoch;worker.shutdownNow();retiring=worker;worker=null;var b=bridge;bridge=null;if(b!=null)b.close();retiringBridge=b;commands.clear();cover=null;coverKey="";lastRead=0;selection="";watching=false;view=new View(List.of(),null,UiText.tr("expertpvp.ui.disabled_20494f41"),false);}
    @Override public synchronized void close(){stop();closed=true;}
    @SuppressWarnings("unchecked") public static Map<String,Object> map(Object v){return v instanceof Map<?,?>?(Map<String,Object>)v:Map.of();}
    private static List<?> list(Object v){return v instanceof List<?> l?l:List.of();}
    private static String text(Map<String,Object> v,String key){return v.get(key) instanceof String s?s:"";}
    private static long number(Object v){try{return v instanceof Number n?n.longValue():Long.parseLong(String.valueOf(v));}catch(Exception e){return 0;}}
    private static double decimal(Object v,double fallback){return v instanceof Number n&&Double.isFinite(n.doubleValue())?n.doubleValue():fallback;}
    public static String time(double seconds){if(!Double.isFinite(seconds)||seconds<0)return "--:--";int s=(int)seconds;return "%d:%02d".formatted(s/60,s%60);}
}
