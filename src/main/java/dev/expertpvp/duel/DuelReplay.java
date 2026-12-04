package dev.expertpvp.duel;

import java.util.*;
import dev.expertpvp.config.ConfigManager;

/** Preview has no sound, drawing, network or configuration side effects. */
public final class DuelReplay {
    public record Result(int matches,int rounds,Set<Long> triggers,Map<Long,String> reasons){ }
    private DuelReplay(){ }
    public static Result run(ServerDuelProfile template,DuelRecording data){
        var profile=ConfigManager.JSON.fromJson(ConfigManager.JSON.toJson(template),ServerDuelProfile.class);
        profile.addresses=new ArrayList<>(List.of(data.server));profile.enabled=true;
        var unique=new HashSet<String>();
        for(var r:profile.rules)unique.add(key(r));
        for(var r:data.selectedRules())if(unique.add(key(r)))profile.rules.add(r);
        if(data.rows.stream().anyMatch(r->r.role==DuelEvent.Role.MATCH_ACCEPTED))profile.notification.notifyAt=ServerDuelProfile.NotifyAt.ACCEPTED;
        var config=new DuelProfiles();config.servers.add(profile);
        int[] counts={0,0};long[] id={0};var triggers=new LinkedHashSet<Long>();var reasons=new LinkedHashMap<Long,String>();
        var detector=new DuelDetector((DuelDetector.Alert a)->{
            counts[a.role()==DuelEvent.Role.ROUND_START?1:0]++;triggers.add(id[0]);
        },()->true,()->0);
        detector.configure(config);detector.connect(data.server,data.self);
        for(var row:data.rows){id[0]=row.id;detector.observe(row.event());reasons.put(row.id,detector.explanation());}
        return new Result(counts[0],counts[1],triggers,reasons);
    }
    private static String key(ServerDuelProfile.Rule r){return r.source+":"+r.change+":"+r.role+":"+r.match+":"+r.pattern;}
}
