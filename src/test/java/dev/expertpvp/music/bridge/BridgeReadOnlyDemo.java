package dev.expertpvp.music.bridge;

import java.nio.file.Path;
import java.time.Duration;
import java.util.*;

/** Read-only CLI for the native helper, with metadata presence flags in place of track details. */
public final class BridgeReadOnlyDemo {
    public static void main(String[] args) throws Exception {
        if(args.length<1||args.length>2)throw new IllegalArgumentException("Usage: BridgeReadOnlyDemo ABSOLUTE_HELPER_EXE [SESSION_ID]");
        Path executable=Path.of(args[0]);
        if(!executable.isAbsolute())throw new IllegalArgumentException("ABSOLUTE_HELPER_REQUIRED");
        try(var bridge=new MusicBridgeSupervisor(List.of(executable.toString()))){
            try{
                bridge.enable();long deadline=System.nanoTime()+8_000_000_000L;
                while(!bridge.ready()&&bridge.diagnostics().lastError().isEmpty()&&System.nanoTime()<deadline)Thread.sleep(10);
                if(!bridge.ready())throw new IllegalStateException("HELPER_NOT_READY");
                var listed=await(bridge.request("list",Map.of(),false));
                Map<?,?> result=object(listed.envelope().get("result"));
                if(!(result.get("sessions") instanceof List<?> sessions)||sessions.size()>32)throw new IllegalStateException("SESSION_LIST_BOUNDS");
                var safeSessions=new ArrayList<Map<String,Object>>();
                for(Object raw:sessions){Map<?,?> entry=object(raw);safeSessions.add(sanitized(entry));}
                System.out.println(BoundedJson.write(Map.of("scope","READ_ONLY_NO_PLAYER_COMMANDS_NO_RAW_METADATA","sessions",safeSessions)));
                if(args.length==2){
                    Map<?,?> selected=null;for(Object raw:sessions){Map<?,?> entry=object(raw);if(args[1].equals(entry.get("session")))selected=entry;}
                    if(selected==null||!(selected.get("generation") instanceof Long generation))throw new IllegalArgumentException("SESSION_NOT_IN_CURRENT_LIST");
                    bridge.selectSession(args[1],generation);
                    var snapshot=await(bridge.request("snapshot",Map.of("thumbnail",false),true));
                    Map<?,?> body=object(snapshot.envelope().get("result"));
                    if(!(body.get("sessions") instanceof List<?> selectedList)||selectedList.size()!=1)throw new IllegalStateException("SCOPED_SNAPSHOT_ENVELOPE");
                    Map<?,?> returned=object(selectedList.getFirst());
                    if(!args[1].equals(returned.get("session"))||!Objects.equals(generation,returned.get("generation")))throw new IllegalStateException("SCOPED_SNAPSHOT_IDENTITY_CHANGED");
                    System.out.println(BoundedJson.write(Map.of("snapshot",sanitized(returned))));
                }
            }finally{
                bridge.disable();boolean retired=bridge.awaitStopped(Duration.ofSeconds(8));
                System.out.println(BoundedJson.write(Map.of("retired",retired,"ownedThreads",bridge.diagnostics().ownedThreads(),"childAlive",bridge.diagnostics().childAlive())));
                if(!retired)throw new IllegalStateException("CLOSE_UNCERTAIN");
            }
        }
    }
    private static MusicBridgeSupervisor.Outcome await(MusicBridgeSupervisor.Ticket ticket)throws Exception{
        long deadline=System.nanoTime()+8_000_000_000L;
        while(ticket.poll().isEmpty()&&System.nanoTime()<deadline)Thread.sleep(10);
        var outcome=ticket.poll().orElseThrow(()->new IllegalStateException("CLI_WAIT_TIMEOUT"));
        if(!outcome.successful())throw new IllegalStateException("REQUEST_"+outcome.status());return outcome;
    }
    private static Map<?,?> object(Object value){if(!(value instanceof Map<?,?> result))throw new IllegalStateException("OBJECT_REQUIRED");return result;}
    private static Map<String,Object> sanitized(Map<?,?> source){
        if(Boolean.TRUE.equals(source.get("stale")))throw new IllegalStateException("NATIVE_SNAPSHOT_STALE");
        var result=new LinkedHashMap<String,Object>();
        for(String key:List.of("session","generation","playbackStatus","repeat","shuffle")){
            Object value=source.get(key);if(value==null||value instanceof Boolean||value instanceof Long||value instanceof String)result.put(key,value);
        }
        result.put("titlePresent",source.get("title") instanceof String title&&!title.isEmpty());
        result.put("artistPresent",source.get("artist") instanceof String artist&&!artist.isEmpty());
        result.put("albumPresent",source.get("album") instanceof String album&&!album.isEmpty());
        var capabilities=new LinkedHashMap<String,Object>();
        if(source.get("capabilities") instanceof Map<?,?> values)for(String key:List.of("play","pause","next","previous","seek","repeat","shuffle"))if(values.get(key) instanceof Boolean value)capabilities.put(key,value);
        result.put("capabilities",capabilities);
        var timeline=new LinkedHashMap<String,Object>();
        if(source.get("timeline") instanceof Map<?,?> values){
            for(String key:List.of("start100ns","end100ns","position100ns","minSeek100ns","maxSeek100ns","lastUpdatedUtc100ns")){
                Object value=values.get(key);if(!(value instanceof String text)||!text.matches("(?:0|-?[1-9][0-9]{0,18})"))throw new IllegalStateException("CANONICAL_STRING_TICKS_REQUIRED");
                Long.parseLong(text);timeline.put(key,text);
            }
            if(values.get("durationKnown") instanceof Boolean known)timeline.put("durationKnown",known);
        }
        result.put("timeline",timeline);return Collections.unmodifiableMap(result);
    }
}
