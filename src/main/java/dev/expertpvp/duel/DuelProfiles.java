package dev.expertpvp.duel;

import dev.expertpvp.config.ClientConfig;
import java.util.*;
import static dev.expertpvp.duel.DuelEvent.*;
import static dev.expertpvp.duel.ServerDuelProfile.Match.*;

public final class DuelProfiles {
    public static final int SCHEMA=2;
    public int schemaVersion=SCHEMA;
    public List<ServerDuelProfile> servers=new ArrayList<>();
    public void validate(){
        if(schemaVersion!=1&&schemaVersion!=SCHEMA)throw new IllegalArgumentException("Unsupported duel profile schema");
        // New fields have conservative initializers; source/rule IDs and user patterns remain unchanged.
        schemaVersion=SCHEMA;
        if(servers==null||servers.size()>32)throw new IllegalArgumentException("profiles_limit");
        Set<String> ids=new HashSet<>();
        for(var server:servers){server.validate();if(!ids.add(server.id))throw new IllegalArgumentException("profile_id");}
    }
    public void advanceVersions(DuelProfiles previous){
        for(ServerDuelProfile next:servers)for(ServerDuelProfile old:previous.servers)if(next.id.equals(old.id)){
            int minimum=old.profileVersion;
            if(!next.sameDetection(old))minimum=Math.addExact(minimum,1);
            next.profileVersion=Math.max(next.profileVersion,minimum);break;
        }
    }
    public static DuelProfiles defaults(ClientConfig legacy){
        var config=new DuelProfiles();var p=legacyTemplate(legacy,true);
        config.servers.add(p);
        if("generic".equals(legacy.duelProfile)){
            var generic=new ServerDuelProfile();generic.id="legacy-generic";generic.name="Generic";generic.addresses.add("*");
            generic.sequence=ServerDuelProfile.Sequence.QUEUE_COUNTDOWN_START;
            add(generic,Source.SYSTEM,Role.QUEUE,"You joined the duel queue.",CONTAINS);
            add(generic,Source.TITLE,Role.COUNTDOWN,"Starting in {number} seconds.",TEMPLATE);
            add(generic,Source.TITLE,Role.MATCH_START,"Fight!",EXACT);
            add(generic,Source.TITLE,Role.MATCH_END,"Victory!",EXACT);
            add(generic,Source.TITLE,Role.MATCH_END,"Defeat!",EXACT);
            config.servers.add(generic);
        }
        return config;
    }
    private static ServerDuelProfile legacyTemplate(ClientConfig legacy,boolean early){
        var p=new ServerDuelProfile();p.id="pvplegacy";p.name="PvP Legacy";
        p.addresses.addAll(List.of("pvplegacy.net","*.pvplegacy.net","vanillalegacy.com","*.vanillalegacy.com"));
        p.notification.tone=legacy.duelSound;
        add(p,Source.SYSTEM,Role.QUEUE,"{self} has joined the queue.",CONTAINS);
        add(p,Source.SYSTEM,Role.COUNTDOWN,"Game starting in",CONTAINS);
        add(p,Source.SYSTEM,Role.COUNTDOWN,"Game is starting in",CONTAINS);
        if(early){
            p.builtinRevision=2;p.notification.notifyAt=ServerDuelProfile.NotifyAt.ACCEPTED;
            add(p,Source.SYSTEM,Role.MATCH_ACCEPTED,"You can use \"/leave\" to leave the game.",CONTAINS);
            p.rules.getLast().startsNewMatch=true;
            add(p,Source.SYSTEM,Role.MATCH_ACCEPTED,"Game starting in",CONTAINS);
            add(p,Source.SYSTEM,Role.MATCH_ACCEPTED,"Game is starting in",CONTAINS);
        }
        add(p,Source.SYSTEM,Role.MATCH_START,"Round 1 has started.",CONTAINS);
        add(p,Source.SYSTEM,Role.ROUND_START,"Round {number} has started.",TEMPLATE);
        add(p,Source.SYSTEM,Role.ROUND_END,"won the round",CONTAINS);
        add(p,Source.SYSTEM,Role.ROUND_END,"round was a draw",CONTAINS);
        if(early)p.rules.getLast().outcome=dev.expertpvp.duel.lifecycle.LifecycleEvent.Outcome.DRAW;
        add(p,Source.SYSTEM,Role.MATCH_END,"won the game",CONTAINS);
        add(p,Source.SYSTEM,Role.MATCH_END,"game was a draw",CONTAINS);
        if(early)p.rules.getLast().outcome=dev.expertpvp.duel.lifecycle.LifecycleEvent.Outcome.DRAW;
        if(early)add(p,Source.SYSTEM,Role.MATCH_END,"Welcome back to the lobby.",EXACT);
        add(p,Source.SYSTEM,Role.CANCEL,"You have left the queue.",CONTAINS);
        add(p,Source.SYSTEM,Role.CANCEL,"The host{text}the queue",TEMPLATE);
        add(p,Source.SYSTEM,Role.CANCEL,"Game failed to start.",CONTAINS);
        if(early){p.builtinRevision=4;p.profileVersion=2;}
        return p;
    }
    /** Upgrade only untouched, unreviewed old built-in rules. User-authored profiles stay intact. */
    public boolean upgradeBuiltins(ClientConfig legacy){
        var old=legacyTemplate(legacy,false);boolean changed=false;
        for(var p:servers)if(p.id.equals("pvplegacy")&&!p.reviewed&&p.builtinRevision==0
                &&p.rules.stream().map(DuelProfiles::key).toList().equals(old.rules.stream().map(DuelProfiles::key).toList())){
            var updated=legacyTemplate(legacy,true);p.rules=updated.rules;p.builtinRevision=updated.builtinRevision;
            p.notification.notifyAt=ServerDuelProfile.NotifyAt.ACCEPTED;changed=true;
        }
        for(var p:servers)if(p.id.equals("pvplegacy")&&p.builtinRevision<2){
            for(var r:p.rules)if(r.source==Source.SYSTEM&&r.change==Change.APPEARED&&r.role==Role.MATCH_ACCEPTED
                    &&r.pattern.equals("You can use \"/leave\" to leave the game.")){
                r.startsNewMatch=true;p.builtinRevision=2;changed=true;
            }
        }
        for(var p:servers)if(p.id.equals("pvplegacy")&&p.builtinRevision<3&&p.rules.size()<64){
            if(p.rules.stream().noneMatch(r->r.source==Source.SYSTEM&&r.pattern.equals("Welcome back to the lobby.")))add(p,Source.SYSTEM,Role.MATCH_END,"Welcome back to the lobby.",EXACT);
            p.builtinRevision=3;changed=true;
        }
        for(var p:servers)if(p.id.equals("pvplegacy")&&p.builtinRevision<4){
            for(var r:p.rules)if(r.source==Source.SYSTEM&&r.change==Change.APPEARED&&r.match==CONTAINS&&r.outcome==dev.expertpvp.duel.lifecycle.LifecycleEvent.Outcome.UNKNOWN
                    &&(r.role==Role.MATCH_END&&r.pattern.equals("game was a draw")||r.role==Role.ROUND_END&&r.pattern.equals("round was a draw")))r.outcome=dev.expertpvp.duel.lifecycle.LifecycleEvent.Outcome.DRAW;
            p.profileVersion=Math.addExact(p.profileVersion,1);p.builtinRevision=4;changed=true;
        }
        return changed;
    }
    private static String key(ServerDuelProfile.Rule r){return r.enabled+":"+r.source+":"+r.change+":"+r.role+":"+r.match+":"+r.pattern;}
    private static void add(ServerDuelProfile p,Source source,Role role,String text,ServerDuelProfile.Match mode){p.rules.add(new ServerDuelProfile.Rule(source,role,text,mode));}
}
