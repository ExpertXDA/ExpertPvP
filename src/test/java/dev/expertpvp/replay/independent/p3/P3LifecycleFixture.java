package dev.expertpvp.replay.independent.p3;

import dev.expertpvp.duel.*;
import dev.expertpvp.duel.lifecycle.*;
import dev.expertpvp.timeline.MatchTimeline;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import static dev.expertpvp.duel.lifecycle.LifecycleEvent.*;

/** Test-profile phrases are deliberate QA literals, never claimed as real server evidence. */
final class P3LifecycleFixture {
    static final UUID SELF=UUID.fromString("00000000-0000-0000-0000-000000000001");
    static final UUID OTHER=UUID.fromString("00000000-0000-0000-0000-000000000002");
    final AtomicLong nanos=new AtomicLong();
    final MatchLifecycleService service=new MatchLifecycleService(()->new MatchTimeline(nanos::get));
    final List<LifecycleEvent> events=new ArrayList<>();
    final DuelProfiles profiles=new DuelProfiles();
    final ServerDuelProfile profile=new ServerDuelProfile();
    long inputId,tick;
    P3LifecycleFixture(){
        profile.id="independent-p3";profile.name="Independent QA literals";profile.profileVersion=7;profile.addresses.add("qa.invalid");
        rule("accept",DuelEvent.Role.MATCH_ACCEPTED,"QA ACCEPTED",ServerDuelProfile.Match.EXACT,Outcome.UNKNOWN).startsNewMatch=true;
        rule("start",DuelEvent.Role.MATCH_START,"QA START",ServerDuelProfile.Match.EXACT,Outcome.UNKNOWN);
        rule("round-start",DuelEvent.Role.ROUND_START,"QA ROUND {number}",ServerDuelProfile.Match.TEMPLATE,Outcome.UNKNOWN);
        rule("round-end",DuelEvent.Role.ROUND_END,"QA ROUND END",ServerDuelProfile.Match.EXACT,Outcome.UNKNOWN);
        rule("end",DuelEvent.Role.MATCH_END,"QA END",ServerDuelProfile.Match.EXACT,Outcome.WIN);
        rule("cancel",DuelEvent.Role.CANCEL,"QA CANCEL",ServerDuelProfile.Match.EXACT,Outcome.UNKNOWN);
        profiles.servers.add(profile);service.subscribe(events::add);service.configure(profiles);service.connect("qa.invalid",SELF,"Self");
        service.participants(List.of(new Participant(SELF,"Self"),new Participant(OTHER,"Opponent")));
    }
    ServerDuelProfile.Rule rule(String id,DuelEvent.Role role,String text,ServerDuelProfile.Match mode,Outcome outcome){
        var rule=new ServerDuelProfile.Rule(DuelEvent.Source.SYSTEM,role,text,mode);rule.id=id;rule.outcome=outcome;profile.rules.add(rule);return rule;
    }
    void say(String text){nanos.addAndGet(50_000_000);service.clientTick(++tick);service.observe(new DuelEvent(++inputId,nanos.get()/1_000_000,DuelEvent.Source.SYSTEM,DuelEvent.Change.APPEARED,text));}
    void advanceHours(long hours){nanos.addAndGet(hours*3_600_000_000_000L);service.clientTick(++tick);}
    void start(){say("QA ACCEPTED");say("QA START");}
    List<LifecycleEvent> kinds(Kind kind){return events.stream().filter(event->event.kind()==kind).toList();}
}
