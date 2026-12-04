package dev.expertpvp.duel;

import dev.expertpvp.config.ClientConfig;
import dev.expertpvp.duel.lifecycle.*;
import dev.expertpvp.timeline.MatchTimeline;
import dev.expertpvp.timeline.EventTimeline;
import java.util.*;
import java.util.function.*;
import static dev.expertpvp.duel.DuelEvent.*;

/** Legacy notification/Studio facade over the single passive lifecycle parser. */
public final class DuelDetector {
    public enum Source { SYSTEM,TITLE,SUBTITLE,ACTIONBAR,SCOREBOARD }
    public enum Profile { PVP_LEGACY,GENERIC }
    public record Alert(Role role,ServerDuelProfile server,ServerDuelProfile.Rule rule) { }
    private final Consumer<Alert> notify;private final BooleanSupplier enabled;private final LongSupplier clock;
    private final MatchLifecycleService lifecycle;private long sequence;
    public DuelDetector(Runnable notify,BooleanSupplier enabled){this(notify,enabled,()->System.nanoTime()/1_000_000);}
    public DuelDetector(Runnable notify,BooleanSupplier enabled,LongSupplier clock){this(alert->notify.run(),enabled,clock);}
    public DuelDetector(Consumer<Alert> notify,BooleanSupplier enabled,LongSupplier clock){
        this(notify,enabled,clock,()->new MatchTimeline(()->Math.multiplyExact(clock.getAsLong(),1_000_000)));
    }
    public DuelDetector(Consumer<Alert> notify,BooleanSupplier enabled,LongSupplier clock,Supplier<EventTimeline> timelineFactory){
        this.notify=Objects.requireNonNull(notify);this.enabled=Objects.requireNonNull(enabled);this.clock=Objects.requireNonNull(clock);
        lifecycle=new MatchLifecycleService(timelineFactory,()->Math.multiplyExact(clock.getAsLong(),1_000_000L));
        lifecycle.subscribe(this::notification);
    }
    public MatchLifecycleService lifecycle(){return lifecycle;}
    public DuelStateMachine machine(){return lifecycle.machine();}
    public ServerDuelProfile server(){return lifecycle.server();}
    public String explanation(){return lifecycle.explanation();}
    public void configure(DuelProfiles profiles){lifecycle.configure(profiles);}
    public void connect(String address){connect(address,"");}
    public void connect(String address,String name){lifecycle.connect(address,null,name);}
    public void disconnect(){lifecycle.disconnect();}
    public void reset(){lifecycle.reset();}
    public void profile(Profile profile){ClientConfig legacy=new ClientConfig();legacy.duelProfile=profile==Profile.GENERIC?"generic":"pvplegacy";configure(DuelProfiles.defaults(legacy));}
    public boolean supported(){return lifecycle.supported();}
    public void observe(Source source,String text){observe(new DuelEvent(++sequence,clock.getAsLong(),DuelEvent.Source.valueOf(source.name()),Change.APPEARED,text));}
    public void observe(DuelEvent event){lifecycle.observe(event);}
    private void notification(LifecycleEvent event){
        if(!enabled.getAsBoolean())return;
        ServerDuelProfile server=lifecycle.profileFor(event.profile());if(server==null)return;
        Role role=switch(event.kind()){
            case ACCEPTED->server.notification.notifyAt==ServerDuelProfile.NotifyAt.ACCEPTED?Role.MATCH_ACCEPTED:Role.NONE;
            case MATCH_START->server.notification.notifyAt==ServerDuelProfile.NotifyAt.START?Role.MATCH_START:Role.NONE;
            case ROUND_START->event.roundId()!=null&&event.roundId()>1&&server.notification.rounds?Role.ROUND_START:Role.NONE;
            default->Role.NONE;
        };
        if(role==Role.NONE)return;
        ServerDuelProfile.Rule rule=server.rules.stream().filter(candidate->candidate.id.equals(event.evidence().ruleId())).findFirst().orElse(null);
        if(rule!=null)notify.accept(new Alert(role,server,rule));
    }
}
