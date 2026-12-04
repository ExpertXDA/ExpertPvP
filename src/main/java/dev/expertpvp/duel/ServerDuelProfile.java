package dev.expertpvp.duel;

import dev.expertpvp.config.ClientConfig;
import dev.expertpvp.duel.lifecycle.LifecycleEvent.Outcome;
import java.util.*;

public final class ServerDuelProfile {
    public enum Sequence { DIRECT, QUEUE_START, COUNTDOWN_START, QUEUE_COUNTDOWN_START }
    public enum Match { EXACT, CONTAINS, TEMPLATE }
    public enum NotifyAt { ACCEPTED, START }
    public String id=UUID.randomUUID().toString();
    public String name="New server";
    public List<String> addresses=new ArrayList<>();
    public boolean enabled=true;
    public boolean reviewed;
    public int builtinRevision;
    /** Detection version is independent of notification preferences and built-in migration revision. */
    public int profileVersion=1,priority;
    public boolean manualOnly;
    public Sequence sequence=Sequence.DIRECT;
    public Notification notification=new Notification();
    public List<Rule> rules=new ArrayList<>();
    public static final class Notification {
        public boolean sound=true,visual=true,rounds=false;
        public ClientConfig.Sound tone=ClientConfig.Sound.CHIME;
        public NotifyAt notifyAt=NotifyAt.START;
        public float volume=1,intensity=.72f,pitch=1;
        public int durationMillis=800;
        public int color=0x68DEFF;
        public void validate(){
            if(tone==null)tone=ClientConfig.Sound.CHIME;
            if(notifyAt==null)notifyAt=NotifyAt.START;
            pitch=Float.isFinite(pitch)?Math.clamp(pitch,.65f,1.5f):1;
            volume=Float.isFinite(volume)?Math.clamp(volume,0,1):1;
            intensity=Float.isFinite(intensity)?Math.clamp(intensity,.1f,1):.72f;
            durationMillis=Math.clamp(durationMillis,400,1500);color&=0xFFFFFF;
        }
    }
    public static final class Rule {
        public String id=UUID.randomUUID().toString(),pattern="";
        public boolean enabled=true;
        public boolean startsNewMatch;
        public int priority;
        public float confidence=1;
        public Outcome outcome=Outcome.UNKNOWN;
        public DuelEvent.Source source=DuelEvent.Source.SYSTEM;
        public DuelEvent.Change change=DuelEvent.Change.APPEARED;
        public DuelEvent.Role role=DuelEvent.Role.NONE;
        public Match match=Match.CONTAINS;
        public Rule(){ }
        public Rule(DuelEvent.Source source,DuelEvent.Role role,String pattern,Match match){
            this.source=source;this.role=role;this.pattern=pattern;this.match=match;
        }
        public DuelText.Matcher compile(){
            if(source==null||source==DuelEvent.Source.MARKER||role==null||role==DuelEvent.Role.NONE||change==null||match==null)
                throw new IllegalArgumentException("rule_role");
            if(priority<-1000||priority>1000||!Float.isFinite(confidence)||confidence<0||confidence>1||outcome==null)
                throw new IllegalArgumentException("rule_evidence");
            return new DuelText.Matcher(pattern,match==Match.TEMPLATE);
        }
    }
    public void validate(){
        if(id==null||!id.matches("[A-Za-z0-9_-]{1,64}"))throw new IllegalArgumentException("profile_id");
        if(name==null||name.isBlank()||name.length()>64)throw new IllegalArgumentException("profile_name");
        if(profileVersion<1||priority<-1000||priority>1000)throw new IllegalArgumentException("profile_version_priority");
        if(addresses==null||addresses.isEmpty()||addresses.size()>16)throw new IllegalArgumentException("profile_address");
        addresses=new ArrayList<>(addresses.stream().map(ServerAddressMatcher::normalizePattern).toList());
        if(sequence==null)sequence=Sequence.DIRECT;
        if(notification==null)notification=new Notification();notification.validate();
        if(rules==null||rules.size()>64)throw new IllegalArgumentException("rules_limit");
        Set<String> ids=new HashSet<>();
        for(Rule rule:rules){
            if(rule==null)throw new IllegalArgumentException("rule_empty");
            if(rule.id==null||!ids.add(rule.id))throw new IllegalArgumentException("rule_id");
            rule.compile();
        }
    }
    /** Notification appearance and profile display metadata cannot rearm detection or advance its version. */
    public boolean sameDetection(ServerDuelProfile other){
        if(other==null||enabled!=other.enabled||manualOnly!=other.manualOnly||priority!=other.priority||sequence!=other.sequence
                ||!Objects.equals(addresses,other.addresses)||rules.size()!=other.rules.size())return false;
        for(int i=0;i<rules.size();i++){
            Rule a=rules.get(i),b=other.rules.get(i);
            if(!Objects.equals(a.id,b.id)||a.enabled!=b.enabled||a.startsNewMatch!=b.startsNewMatch||a.source!=b.source||a.change!=b.change
                    ||a.role!=b.role||a.match!=b.match||!Objects.equals(a.pattern,b.pattern)||a.priority!=b.priority
                    ||Float.compare(a.confidence,b.confidence)!=0||a.outcome!=b.outcome)return false;
        }
        return true;
    }
}
