package dev.expertpvp.duel;

import dev.expertpvp.config.ClientConfig;
import java.time.Instant;
import java.util.*;
import java.util.function.LongSupplier;
import static dev.expertpvp.duel.DuelEvent.*;

/** Manual, bounded recording; no background collection when idle. */
public final class DuelRecorder {
    private record Candidate(ServerDuelProfile.Rule rule,DuelText.Matcher matcher){ }
    private static final List<Candidate> CANDIDATES=DuelProfiles.defaults(new ClientConfig()).servers.getFirst().rules.stream()
            .map(r->new Candidate(r,r.compile())).toList();
    private final LongSupplier clock;
    private DuelRecording current,last;
    private long began,nextId;
    private int byteEstimate;
    public DuelRecorder(){this(()->System.nanoTime()/1_000_000);}
    public DuelRecorder(LongSupplier clock){this.clock=clock;}
    public boolean active(){return current!=null;}
    public DuelRecording current(){return current;}
    public DuelRecording last(){return last;}
    public void last(DuelRecording loaded){last=loaded;}
    public void start(String server,String self){
        if(active())throw new IllegalStateException("record_active");
        current=new DuelRecording();current.server=server;current.self=self;current.created=Instant.now().toString();began=clock.getAsLong();nextId=0;byteEstimate=4096;
    }
    public DuelRecording stop(String reason){
        if(current==null)return last;
        current.stopReason=reason;last=current;current=null;return last;
    }
    public void marker(){if(active())observe(Source.MARKER,"•",Change.APPEARED);}
    public void observe(Source source,String text,Change change){
        if(current==null)return;
        text=DuelText.clean(text);
        if(text.isEmpty()||(source==Source.SYSTEM||source==Source.ACTIONBAR)&&DuelText.playerLine(text))return;
        long time=Math.max(0,clock.getAsLong()-began);
        if(!current.rows.isEmpty()){
            var previous=current.rows.getLast();
            if(previous.source==source&&previous.change==change&&previous.text.equals(text)&&time-previous.lastMillis<800){
                previous.count++;previous.lastMillis=time;return;
            }
        }
        var row=new DuelRecording.Row();row.id=++nextId;row.millis=row.lastMillis=time;row.source=source;row.change=change;row.text=text;
        row.suggestion=suggest(source,text,change,current.self);row.pattern=DuelText.suggestedPattern(text,current.self,row.suggestion);
        row.match=row.pattern.contains("{self}")||row.pattern.contains("{number}")?ServerDuelProfile.Match.TEMPLATE:ServerDuelProfile.Match.EXACT;
        int rowBudget=(row.text.length()+row.pattern.length())*6+512;
        if(byteEstimate+rowBudget>1_800_000){stop("size");return;}
        byteEstimate+=rowBudget;
        current.rows.add(row);
        if(current.rows.size()>=DuelRecording.LIMIT)stop("limit");
    }
    public static Role suggest(Source source,String text,Change change,String self){
        if(source==Source.MARKER||change==Change.DISAPPEARED)return Role.NONE;
        for(var candidate:CANDIDATES)if(candidate.rule.role==Role.MATCH_ACCEPTED&&candidate.rule.source==source&&candidate.matcher.matches(text,self,false))return Role.MATCH_ACCEPTED;
        for(var candidate:CANDIDATES)if(candidate.rule.source==source&&candidate.matcher.matches(text,self,false))return candidate.rule.role;
        String clean=DuelText.clean(text).toLowerCase(Locale.ROOT);
        if((source==Source.TITLE||source==Source.SUBTITLE)&&clean.matches("[1-5]"))return Role.COUNTDOWN;
        if(clean.contains("starting in")||clean.contains("starts in")||clean.contains("начало через")||clean.contains("начнётся через"))return Role.COUNTDOWN;
        if((clean.contains("round 1")||clean.contains("раунд 1"))&&(clean.contains("has started")||clean.contains("начал")))return Role.MATCH_START;
        if((clean.contains("round")||clean.contains("раунд"))&&(clean.contains("has started")||clean.contains("начал")))return Role.ROUND_START;
        if(clean.equals("fight!")||clean.equals("duel started!")||clean.equals("match started!")||clean.equals("бой начался!")||clean.equals("дуэль началась!"))return Role.MATCH_START;
        if(clean.equals("victory!")||clean.equals("defeat!")||clean.equals("draw!"))return Role.MATCH_END;
        return Role.NONE;
    }
}
