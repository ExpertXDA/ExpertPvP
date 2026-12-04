package dev.expertpvp.modules;

import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.google.gson.stream.JsonWriter;
import dev.expertpvp.analytics.*;
import dev.expertpvp.timeline.TimelineStamp;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static dev.expertpvp.analytics.AnalyticsModel.*;

/** Own schema1 positional JSON. Closed enum discriminators; no reflective/interface/class-name deserialization. */
final class MatchSummaryCodec {
    static final int MAX_EVENTS=262144,MAX_ROUNDS=8192,MAX_MOMENTS=32768,MAX_METRICS=128;
    private enum Kind { PHYSICAL_CLICK,ATTACK_ATTEMPT,SWING,HIT_EVIDENCE,SELF_HEALTH,DAMAGE_OBSERVED,CRITICAL_OBSERVED,PING_SAMPLE,PARTICIPANT_PING,SELF_LIFE,SPATIAL_BOUNDARY,BOUNDARY,COVERAGE_GAP,COLLECTION_STATE }
    private MatchSummaryCodec(){}
    static void write(MatchSummary s,Writer output)throws IOException{
        validate(s);JsonWriter w=new JsonWriter(output);w.setSerializeNulls(true);w.beginObject().name("schema").value(1).name("summary").beginArray();
        uuid(w,s.matchId());uuid(w,s.selfId());stamp(w,s.start());stamp(w,s.end());en(w,s.outcome());str(w,s.reason(),256);str(w,s.metricVersion(),128);w.value(s.partial());
        metrics(w,s.metrics());w.beginArray();for(RoundSummary r:s.rounds()){w.beginArray().value(r.roundId()).value(r.startUs()).value(r.endUs());en(w,r.outcome());w.value(r.coverage());metrics(w,r.metrics());w.endArray();}w.endArray();
        w.beginArray();for(KeyMoment m:s.moments())moment(w,m);w.endArray();archive(w,s.archive());w.endArray().endObject();w.flush();
    }
    static MatchSummary read(Reader input)throws IOException{
        try{
            JsonReader r=new JsonReader(new GuardedReader(input));r.setStrictness(Strictness.STRICT);r.beginObject();field(r,"schema");if(natural(r)!=1)throw bad("SUMMARY_SCHEMA");field(r,"summary");r.beginArray();
            UUID id=uuid(r),self=uuid(r);TimelineStamp start=stamp(r),end=stamp(r);Outcome outcome=en(r,Outcome.class);String reason=str(r,256),version=str(r,128);boolean partial=bool(r);Map<String,MetricResult> metrics=metrics(r);
            List<RoundSummary> rounds=new ArrayList<>();r.beginArray();while(r.hasNext()){cap(rounds.size(),MAX_ROUNDS);r.beginArray();rounds.add(new RoundSummary(natural(r),natural(r),natural(r),en(r,Outcome.class),number(r),metrics(r)));r.endArray();}r.endArray();
            List<KeyMoment> moments=new ArrayList<>();r.beginArray();while(r.hasNext()){cap(moments.size(),MAX_MOMENTS);moments.add(moment(r));}r.endArray();Archive archive=archive(r);r.endArray();r.endObject();if(r.peek()!=JsonToken.END_DOCUMENT)throw bad("SUMMARY_TRAILING");
            MatchSummary summary=new MatchSummary(id,self,start,end,outcome,reason,version,metrics,rounds,moments,archive,partial);validate(summary);return summary;
        }catch(RuntimeException failure){throw new IOException("SUMMARY_INVALID: "+failure.getMessage(),failure);}
    }
    private static void archive(JsonWriter w,Archive a)throws IOException{
        w.beginArray();uuid(w,a.matchId());uuid(w,a.selfId());stamp(w,a.logicalStart());config(w,a.config());w.beginArray();
        for(ObservedEvent e:a.events()){w.beginArray();stamp(w,e.stamp());nullableLong(w,e.roundId());en(w,e.quality());en(w,e.provenance());str(w,e.sourceId(),256);observation(w,e.data());w.endArray();}w.endArray();
        stamp(w,a.finishedAt());en(w,a.outcome());str(w,a.reason(),256);stamp(w,a.overflowAt());w.endArray();
    }
    private static Archive archive(JsonReader r)throws IOException{
        r.beginArray();UUID id=uuid(r),self=uuid(r);TimelineStamp start=stamp(r);AnalyticsConfig config=config(r);List<ObservedEvent> events=new ArrayList<>();r.beginArray();
        while(r.hasNext()){cap(events.size(),Math.min(MAX_EVENTS,config.maxEvents()));r.beginArray();TimelineStamp stamp=stamp(r);Long round=nullableLong(r);Quality quality=en(r,Quality.class);Provenance provenance=en(r,Provenance.class);String source=str(r,256);Observation data=observation(r);r.endArray();events.add(new ObservedEvent(stamp,round,data,quality,provenance,source));}r.endArray();
        TimelineStamp end=stamp(r);Outcome outcome=en(r,Outcome.class);String reason=str(r,256);TimelineStamp overflow=stamp(r);r.endArray();return new Archive(id,self,start,config,events,end,outcome,reason,overflow);
    }
    private static void config(JsonWriter w,AnalyticsConfig c)throws IOException{
        MetricDefinitions d=c.definitions();w.beginArray().beginArray();str(w,d.metricVersion(),128);w.value(d.readyCooldown()).value(d.comboGapUs()).value(d.pingMaxGapUs()).value(d.pingSpikeDeltaMs()).value(d.highPingThresholdMs()).value(d.minimumHighPingSamples()).endArray();
        w.value(c.maxEvents()).value(c.keepSummaryWhenDisabled()).beginArray();for(var card:c.cards()){w.beginArray();str(w,card.id(),64);w.value(card.order()).value(card.visible()).endArray();}w.endArray().endArray();
    }
    private static AnalyticsConfig config(JsonReader r)throws IOException{
        r.beginArray();r.beginArray();MetricDefinitions d=new MetricDefinitions(str(r,128),number(r),natural(r),natural(r),integer(r,Integer.MAX_VALUE),integer(r,Integer.MAX_VALUE),integer(r,1024));r.endArray();int max=integer(r,MAX_EVENTS);boolean keep=bool(r);
        List<AnalyticsConfig.CardSelection> cards=new ArrayList<>();r.beginArray();while(r.hasNext()){cap(cards.size(),64);r.beginArray();cards.add(new AnalyticsConfig.CardSelection(str(r,64),integer(r,1024),bool(r)));r.endArray();}r.endArray();r.endArray();return new AnalyticsConfig(d,max,keep,cards);
    }
    private static void metrics(JsonWriter w,Map<String,MetricResult> metrics)throws IOException{
        if(metrics.size()>MAX_METRICS)throw bad("SUMMARY_METRICS_CAP");w.beginObject();for(var entry:new TreeMap<>(metrics).entrySet()){
            text(entry.getKey(),128);w.name(entry.getKey());MetricResult m=entry.getValue();w.beginArray();nullableDouble(w,m.value());nullableDouble(w,m.denominator());w.value(m.coverage());en(w,m.quality());provenance(w,m.provenance());str(w,m.metricVersion(),128);str(w,m.unit(),64);str(w,m.method(),1024);w.endArray();}w.endObject();
    }
    private static Map<String,MetricResult> metrics(JsonReader r)throws IOException{
        Map<String,MetricResult> result=new LinkedHashMap<>();r.beginObject();while(r.hasNext()){cap(result.size(),MAX_METRICS);String key=r.nextName();text(key,128);if(result.containsKey(key))throw bad("SUMMARY_DUPLICATE");r.beginArray();MetricResult value=new MetricResult(nullableDouble(r),nullableDouble(r),number(r),en(r,Quality.class),provenance(r),str(r,128),str(r,64),str(r,1024));r.endArray();result.put(key,value);}r.endObject();return result;
    }
    private static void moment(JsonWriter w,KeyMoment m)throws IOException{
        w.beginArray();uuid(w,m.eventId());stamp(w,m.stamp());nullableLong(w,m.roundId());en(w,m.kind());en(w,m.quality());provenance(w,m.provenance());nullableLong(w,m.rangeEndUs());nullableLong(w,m.sourceEventSeq());
        if(m.numbers().size()>16)throw bad("SUMMARY_MOMENT_NUMBERS_CAP");w.beginObject();for(var e:new TreeMap<>(m.numbers()).entrySet()){text(e.getKey(),64);w.name(e.getKey());finite(e.getValue());w.value(e.getValue());}w.endObject();str(w,m.note(),4096);w.endArray();
    }
    private static KeyMoment moment(JsonReader r)throws IOException{
        r.beginArray();UUID id=uuid(r);TimelineStamp stamp=stamp(r);Long round=nullableLong(r);MomentKind kind=en(r,MomentKind.class);Quality quality=en(r,Quality.class);Set<Provenance> provenance=provenance(r);Long end=nullableLong(r),source=nullableLong(r);
        Map<String,Double> values=new LinkedHashMap<>();r.beginObject();while(r.hasNext()){cap(values.size(),16);String key=r.nextName();text(key,64);if(values.putIfAbsent(key,number(r))!=null)throw bad("SUMMARY_DUPLICATE");}r.endObject();String note=str(r,4096);r.endArray();return new KeyMoment(id,stamp,round,kind,quality,provenance,end,source,values,note);
    }
    private static void observation(JsonWriter w,Observation value)throws IOException{
        w.beginArray();
        switch(value){
            case PhysicalClick x->{en(w,Kind.PHYSICAL_CLICK);en(w,x.button());w.value(x.gameplay());}
            case AttackAttempt x->{en(w,Kind.ATTACK_ATTEMPT);uuid(w,x.target());nullableDouble(w,x.ownCooldown());nullableDouble(w,x.distance());en(w,x.formula());w.value(x.eligibleForConfirmedOutcome());}
            case Swing x->{en(w,Kind.SWING);en(w,x.hand());}
            case HitEvidence x->{en(w,Kind.HIT_EVIDENCE);nullableLong(w,x.attemptEventSeq());uuid(w,x.actor());uuid(w,x.target());en(w,x.outcome());nullableDouble(w,x.damage());nullableBoolean(w,x.critical());}
            case SelfHealth x->{en(w,Kind.SELF_HEALTH);w.value(x.health()).value(x.maxHealth()).value(x.absorption());}
            case DamageObserved x->{en(w,Kind.DAMAGE_OBSERVED);uuid(w,x.actor());uuid(w,x.target());nullableDouble(w,x.amount());}
            case CriticalObserved x->{en(w,Kind.CRITICAL_OBSERVED);uuid(w,x.actor());uuid(w,x.target());w.value(x.confirmed());}
            case PingSample x->{en(w,Kind.PING_SAMPLE);w.value(x.milliseconds());}
            case ParticipantPing x->{en(w,Kind.PARTICIPANT_PING);uuid(w,x.participant());str(w,x.name(),128);w.value(x.milliseconds());}
            case SelfLife x->{en(w,Kind.SELF_LIFE);w.value(x.alive()).value(x.resurrection());}
            case SpatialBoundary x->{en(w,Kind.SPATIAL_BOUNDARY);uuid(w,x.entity());}
            case Boundary x->{en(w,Kind.BOUNDARY);en(w,x.kind());en(w,x.outcome());str(w,x.reason(),256);}
            case CoverageGap x->{en(w,Kind.COVERAGE_GAP);str(w,x.reason(),256);}
            case CollectionState x->{en(w,Kind.COLLECTION_STATE);w.value(x.enabled());nullableLong(w,x.roundId());nullableLong(w,x.actualRoundStartUs());}
        }
        w.endArray();
    }
    private static Observation observation(JsonReader r)throws IOException{
        r.beginArray();Kind kind=en(r,Kind.class);Observation value=switch(kind){
            case PHYSICAL_CLICK->new PhysicalClick(en(r,Button.class),bool(r));
            case ATTACK_ATTEMPT->new AttackAttempt(uuid(r),nullableDouble(r),nullableDouble(r),enNullable(r,DistanceFormula.class),bool(r));
            case SWING->new Swing(en(r,Hand.class));
            case HIT_EVIDENCE->new HitEvidence(nullableLong(r),uuid(r),uuid(r),en(r,HitOutcome.class),nullableDouble(r),nullableBoolean(r));
            case SELF_HEALTH->new SelfHealth(number(r),number(r),number(r));
            case DAMAGE_OBSERVED->new DamageObserved(uuid(r),uuid(r),nullableDouble(r));
            case CRITICAL_OBSERVED->new CriticalObserved(uuid(r),uuid(r),bool(r));
            case PING_SAMPLE->new PingSample(integer(r,Integer.MAX_VALUE));
            case PARTICIPANT_PING->new ParticipantPing(uuid(r),str(r,128),integer(r,Integer.MAX_VALUE));
            case SELF_LIFE->new SelfLife(bool(r),bool(r));
            case SPATIAL_BOUNDARY->new SpatialBoundary(uuid(r));
            case BOUNDARY->new Boundary(en(r,BoundaryKind.class),en(r,Outcome.class),str(r,256));
            case COVERAGE_GAP->new CoverageGap(str(r,256));
            case COLLECTION_STATE->new CollectionState(bool(r),nullableLong(r),nullableLong(r));
        };r.endArray();return value;
    }
    private static void provenance(JsonWriter w,Set<Provenance> values)throws IOException{w.beginArray();for(Provenance p:new TreeSet<>(values))en(w,p);w.endArray();}
    private static Set<Provenance> provenance(JsonReader r)throws IOException{EnumSet<Provenance> result=EnumSet.noneOf(Provenance.class);r.beginArray();while(r.hasNext()){cap(result.size(),Provenance.values().length);if(!result.add(en(r,Provenance.class)))throw bad("SUMMARY_DUPLICATE");}r.endArray();return result;}
    private static void stamp(JsonWriter w,TimelineStamp s)throws IOException{if(s==null){w.nullValue();return;}w.beginArray().value(s.timeUs()).value(s.eventSeq()).value(s.clientTickSeq()).endArray();}
    private static TimelineStamp stamp(JsonReader r)throws IOException{if(nil(r))return null;r.beginArray();TimelineStamp value=new TimelineStamp(natural(r),natural(r),natural(r));r.endArray();return value;}
    private static void uuid(JsonWriter w,UUID id)throws IOException{if(id==null)w.nullValue();else w.value(id.toString());}
    private static UUID uuid(JsonReader r)throws IOException{if(nil(r))return null;String text=str(r,36);try{UUID id=UUID.fromString(text);if(!id.toString().equals(text))throw bad("SUMMARY_UUID");return id;}catch(IllegalArgumentException failure){throw bad("SUMMARY_UUID");}}
    private static void en(JsonWriter w,Enum<?> value)throws IOException{if(value==null)w.nullValue();else w.value(value.name());}
    private static <T extends Enum<T>> T en(JsonReader r,Class<T> type)throws IOException{String value=str(r,64);try{return Enum.valueOf(type,value);}catch(IllegalArgumentException failure){throw bad("SUMMARY_ENUM");}}
    private static <T extends Enum<T>> T enNullable(JsonReader r,Class<T> type)throws IOException{return nil(r)?null:en(r,type);}
    private static void nullableLong(JsonWriter w,Long value)throws IOException{if(value==null)w.nullValue();else w.value(value);}
    private static Long nullableLong(JsonReader r)throws IOException{return nil(r)?null:natural(r);}
    private static void nullableDouble(JsonWriter w,Double value)throws IOException{if(value==null)w.nullValue();else{finite(value);w.value(value);}}
    private static Double nullableDouble(JsonReader r)throws IOException{return nil(r)?null:number(r);}
    private static void nullableBoolean(JsonWriter w,Boolean value)throws IOException{if(value==null)w.nullValue();else w.value(value);}
    private static Boolean nullableBoolean(JsonReader r)throws IOException{return nil(r)?null:bool(r);}
    private static boolean nil(JsonReader r)throws IOException{if(r.peek()!=JsonToken.NULL)return false;r.nextNull();return true;}
    private static boolean bool(JsonReader r)throws IOException{if(r.peek()!=JsonToken.BOOLEAN)throw bad("SUMMARY_BOOLEAN");return r.nextBoolean();}
    private static long natural(JsonReader r)throws IOException{if(r.peek()!=JsonToken.NUMBER)throw bad("SUMMARY_INTEGER");String value=r.nextString();if(!value.matches("0|[1-9][0-9]{0,18}"))throw bad("SUMMARY_INTEGER");try{return Long.parseLong(value);}catch(NumberFormatException failure){throw bad("SUMMARY_INTEGER");}}
    private static int integer(JsonReader r,int maximum)throws IOException{long value=natural(r);if(value>maximum)throw bad("SUMMARY_COUNT");return (int)value;}
    private static double number(JsonReader r)throws IOException{if(r.peek()!=JsonToken.NUMBER)throw bad("SUMMARY_NUMBER");double value;try{value=Double.parseDouble(r.nextString());}catch(NumberFormatException failure){throw bad("SUMMARY_NUMBER");}finite(value);return value;}
    private static String str(JsonReader r,int maximum)throws IOException{if(r.peek()!=JsonToken.STRING)throw bad("SUMMARY_STRING");String value=r.nextString();text(value,maximum);return value;}
    private static void str(JsonWriter w,String value,int maximum)throws IOException{text(value,maximum);w.value(value);}
    private static void text(String value,int maximum)throws IOException{if(value==null||value.length()>maximum||!StandardCharsets.UTF_8.newEncoder().canEncode(value)||value.getBytes(StandardCharsets.UTF_8).length>maximum)throw bad("SUMMARY_STRING_LIMIT");}
    private static void finite(double value)throws IOException{if(!Double.isFinite(value))throw bad("SUMMARY_NONFINITE");}
    private static void field(JsonReader r,String expected)throws IOException{if(!r.hasNext()||!r.nextName().equals(expected))throw bad("SUMMARY_FIELD");}
    private static void cap(int current,int maximum)throws IOException{if(current>=maximum)throw bad("SUMMARY_COUNT");}
    private static IOException bad(String code){return new IOException(code);}
    static void validate(MatchSummary s)throws IOException{
        Archive a=s.archive();if(a.finishedAt()==null||!s.matchId().equals(a.matchId())||!s.selfId().equals(a.selfId())||!s.start().equals(a.logicalStart())||!s.end().equals(a.finishedAt())||s.end().compareTo(s.start())<0||s.outcome()!=a.outcome()||!s.reason().equals(a.reason()))throw bad("SUMMARY_IDENTITY");
        if(a.events().size()>Math.min(MAX_EVENTS,a.config().maxEvents())||s.rounds().size()>MAX_ROUNDS||s.moments().size()>MAX_MOMENTS||s.metrics().size()>MAX_METRICS)throw bad("SUMMARY_COUNT");
        TimelineStamp previous=null;for(ObservedEvent e:a.events()){
            TimelineStamp stamp=e.stamp();if(stamp.timeUs()<s.start().timeUs()||stamp.timeUs()>s.end().timeUs()||stamp.eventSeq()>s.end().eventSeq()||stamp.clientTickSeq()>s.end().clientTickSeq()
                ||previous!=null&&(stamp.timeUs()<previous.timeUs()||stamp.eventSeq()<=previous.eventSeq()||stamp.clientTickSeq()<previous.clientTickSeq()))throw bad("SUMMARY_EVENT_ORDER");previous=stamp;
        }
        Set<Long> rounds=new HashSet<>();for(RoundSummary r:s.rounds())if(!rounds.add(r.roundId())||r.startUs()<s.start().timeUs()||r.endUs()>s.end().timeUs()||r.metrics().size()>MAX_METRICS)throw bad("SUMMARY_ROUND");
        Set<UUID> moments=new HashSet<>();for(KeyMoment m:s.moments())if(!moments.add(m.eventId())||m.stamp().timeUs()<s.start().timeUs()||m.stamp().timeUs()>s.end().timeUs()||m.rangeEndUs()!=null&&m.rangeEndUs()>s.end().timeUs()
            ||m.sourceEventSeq()!=null&&m.sourceEventSeq()>s.end().eventSeq()||m.kind()!=MomentKind.MANUAL&&m.stamp().eventSeq()>s.end().eventSeq())throw bad("SUMMARY_MOMENT");
    }
    /** Bound token construction before Gson can materialize a giant string/number; parser nesting is bounded as well. */
    private static final class GuardedReader extends FilterReader {
        boolean string,escaped;int stringChars,depth,numberChars;
        GuardedReader(Reader input){super(input);}
        private void check(int c)throws IOException{
            if(string){if(++stringChars>24577)throw bad("SUMMARY_STRING_LIMIT");if(escaped){escaped=false;return;}if(c=='\\'){escaped=true;return;}if(c=='"'){string=false;stringChars=0;}return;}
            if(c=='"'){string=true;stringChars=0;numberChars=0;return;}
            if(c=='['||c=='{'){if(++depth>32)throw bad("SUMMARY_DEPTH");}else if(c==']'||c=='}'){if(--depth<0)throw bad("SUMMARY_DEPTH");}
            if(c=='-'||c=='+'||c=='.'||c=='e'||c=='E'||c>='0'&&c<='9'){if(++numberChars>128)throw bad("SUMMARY_NUMBER_LIMIT");}else numberChars=0;
        }
        @Override public int read()throws IOException{int c=super.read();if(c>=0)check(c);return c;}
        @Override public int read(char[] buffer,int offset,int length)throws IOException{int count=super.read(buffer,offset,length);for(int i=0;i<count;i++)check(buffer[offset+i]);return count;}
    }
}
