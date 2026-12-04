package dev.expertpvp.modules;

import com.google.gson.Strictness;
import com.google.gson.stream.*;
import dev.expertpvp.analytics.*;
import dev.expertpvp.analytics.AnalyticsModel.*;
import dev.expertpvp.replay.storage.ByteBudget;
import dev.expertpvp.timeline.TimelineStamp;
import java.io.*;
import java.nio.channels.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.security.*;
import java.util.*;
import java.util.function.BooleanSupplier;

/** Synchronous worker-side closed-schema projection. Archive observations are validated one at a time. */
public final class StoredSummaryProjectionReader {
    private static final long MAX_BYTES=32L*1024*1024,TEMPORARY_BYTES=8L*1024*1024;
    private final ByteBudget budget;
    public StoredSummaryProjectionReader(ByteBudget budget){this.budget=Objects.requireNonNull(budget);}
    public record SummaryProjection(UUID matchId,UUID selfId,TimelineStamp start,TimelineStamp end,Outcome outcome,
                                    String reason,String metricVersion,Map<String,MetricResult> metrics,
                                    List<RoundSummary> rounds,List<KeyMoment> moments,boolean partial,
                                    List<ParticipantLatency.Series> latency,MetricDefinitions latencyRules) implements SummaryView {
        public SummaryProjection(UUID id,UUID self,TimelineStamp start,TimelineStamp end,Outcome outcome,String reason,String version,Map<String,MetricResult> metrics,List<RoundSummary> rounds,List<KeyMoment> moments,boolean partial){
            this(id,self,start,end,outcome,reason,version,metrics,rounds,moments,partial,List.of(),MetricDefinitions.v2());
        }
        public SummaryProjection{metrics=Map.copyOf(metrics);rounds=List.copyOf(rounds);moments=List.copyOf(moments);latency=List.copyOf(latency);}
    }
    public static final class ProjectedSummary implements AutoCloseable {
        private SummaryProjection view;private final ByteBudget.Account charge;private final long bytes;private final String sha256;
        private ProjectedSummary(SummaryProjection view,ByteBudget.Account charge,long bytes,String sha256){this.view=view;this.charge=charge;this.bytes=bytes;this.sha256=sha256;}
        public synchronized SummaryView view(){if(view==null)throw new IllegalStateException("Summary projection released");return view;}
        public long sourceBytes(){return bytes;}public String sha256(){return sha256;}
        @Override public synchronized void close(){if(view!=null){view=null;charge.close();}}
    }
    private record Identity(Object key,FileTime created,FileTime modified,long size,Path real){}
    /** The exact UUID leaf may live in the global summary directory or a separately guarded import namespace. */
    public ProjectedSummary read(Path exactSummaryFile,UUID expectedSourceMatchId,BooleanSupplier cancelled)throws IOException{
        Objects.requireNonNull(expectedSourceMatchId);Objects.requireNonNull(cancelled);check(cancelled);
        Path path=Objects.requireNonNull(exactSummaryFile).toAbsolutePath().normalize();
        require(path.getFileName().toString().equals(expectedSourceMatchId+".combat.json"),"SUMMARY_PATH_IDENTITY");
        Identity before=identity(path);require(before.size()<=MAX_BYTES,"SUMMARY_FILE_LIMIT");var charge=budget.account();boolean transferred=false;
        try(var temporary=budget.reserve(TEMPORARY_BYTES)){
            charge.grow(4096);Set<OpenOption> options=new HashSet<>(List.of(StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS));
            if(System.getProperty("os.name","").startsWith("Windows")){options.add(com.sun.nio.file.ExtendedOpenOption.NOSHARE_WRITE);options.add(com.sun.nio.file.ExtendedOpenOption.NOSHARE_DELETE);}
            MessageDigest digest=sha();SummaryProjection projection;
            try(var channel=FileChannel.open(path,options);var raw=Channels.newInputStream(channel);var input=new CheckedInput(raw,cancelled,MAX_BYTES,digest)){
                require(channel.size()==before.size(),"SUMMARY_SOURCE_CHANGED");projection=new Parser(expectedSourceMatchId,input,cancelled,charge).parse();
                require(input.count==before.size()&&channel.size()==before.size(),"SUMMARY_SOURCE_CHANGED");
            }
            require(before.equals(identity(path)),"SUMMARY_SOURCE_CHANGED");check(cancelled);
            var result=new ProjectedSummary(projection,charge,before.size(),HexFormat.of().formatHex(digest.digest()));transferred=true;return result;
        }catch(IllegalArgumentException|IllegalStateException failure){throw new IOException("SUMMARY_INVALID",failure);}
        finally{if(!transferred)charge.close();}
    }
    /** Shared transport validation: consumes a bounded borrowed stream without closing it or retaining its archive. */
    public static void validateStream(UUID expectedSourceMatchId,InputStream input,ByteBudget budget,BooleanSupplier cancelled)throws IOException{
        Objects.requireNonNull(expectedSourceMatchId);Objects.requireNonNull(input);Objects.requireNonNull(cancelled);
        try(var temporary=budget.reserve(TEMPORARY_BYTES)){
            new Parser(expectedSourceMatchId,new CheckedInput(input,cancelled,MAX_BYTES,null),cancelled,null).parse();
        }catch(IllegalArgumentException|IllegalStateException failure){throw new IOException("SUMMARY_INVALID",failure);}
    }
    private static Identity identity(Path path)throws IOException{
        Path at=path.getRoot();require(at!=null,"SUMMARY_PATH");for(Path component:path){at=at.resolve(component);var a=Files.readAttributes(at,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);boolean leaf=at.equals(path);require(!a.isSymbolicLink()&&!a.isOther()&&(leaf?a.isRegularFile():a.isDirectory()),"SUMMARY_PATH");require(at.toRealPath().equals(at.toRealPath(LinkOption.NOFOLLOW_LINKS)),"SUMMARY_PATH");}
        var a=Files.readAttributes(path,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);return new Identity(a.fileKey(),a.creationTime(),a.lastModifiedTime(),a.size(),path.toRealPath(LinkOption.NOFOLLOW_LINKS));
    }
    private static MessageDigest sha(){try{return MessageDigest.getInstance("SHA-256");}catch(NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}}
    private static void check(BooleanSupplier cancel)throws IOException{if(cancel.getAsBoolean())throw new IOException("CANCELLED");}
    private static void require(boolean condition,String code)throws IOException{if(!condition)throw new IOException(code);}
    private static final class CheckedInput extends FilterInputStream {
        final BooleanSupplier cancel;final long limit;final MessageDigest digest;long count;
        CheckedInput(InputStream input,BooleanSupplier cancel,long limit,MessageDigest digest){super(input);this.cancel=cancel;this.limit=limit;this.digest=digest;}
        private void accepted(int n)throws IOException{if(n>0){require(n<=limit-count,"SUMMARY_FILE_LIMIT");count+=n;}}
        @Override public int read()throws IOException{check(cancel);int value=in.read();if(value>=0){accepted(1);if(digest!=null)digest.update((byte)value);}return value;}
        @Override public int read(byte[] bytes,int offset,int length)throws IOException{check(cancel);int n=in.read(bytes,offset,(int)Math.min(length,Math.max(1,limit-count+1)));accepted(n);if(n>0&&digest!=null)digest.update(bytes,offset,n);return n;}
        @Override public void close()throws IOException{in.close();}
    }
    private static final class Parser {
        final UUID expected;final JsonReader r;final BooleanSupplier cancel;final ByteBudget.Account retained;
        Parser(UUID expected,InputStream input,BooleanSupplier cancel,ByteBudget.Account retained){this.expected=expected;this.cancel=cancel;this.retained=retained;
            var decoder=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT);
            r=new JsonReader(new Guard(new InputStreamReader(input,decoder)));r.setStrictness(Strictness.STRICT);
        }
        void charge(long bytes)throws IOException{if(retained!=null)retained.grow(bytes);}
        void strings(String... values)throws IOException{long bytes=0;for(String value:values)bytes+=96L+2L*value.length();charge(bytes);}
        SummaryProjection parse()throws IOException{
            check(cancel);r.beginObject();field("schema");require(natural()==1,"SUMMARY_SCHEMA");field("summary");r.beginArray();UUID id=uuid(false),self=uuid(false);require(id.equals(expected),"SUMMARY_IDENTITY");TimelineStamp start=stamp(false),end=stamp(false);require(end.compareTo(start)>=0,"SUMMARY_ORDER");Outcome outcome=en(Outcome.class);String reason=text(256),version=text(128);boolean partial=bool();strings(reason,version);var metrics=metrics();
            var roundIds=new HashSet<Long>();var rounds=new ArrayList<RoundSummary>();r.beginArray();while(r.hasNext()){check(cancel);require(roundIds.size()<8192,"SUMMARY_ROUND_CAP");charge(512);r.beginArray();long round=natural(),began=natural(),ended=natural();Outcome result=en(Outcome.class);double coverage=number();var values=metrics();r.endArray();var value=new RoundSummary(round,began,ended,result,coverage,values);require(roundIds.add(round)&&began>=start.timeUs()&&ended<=end.timeUs(),"SUMMARY_ROUND");if(retained!=null)rounds.add(value);}r.endArray();
            var momentIds=new HashSet<UUID>();var moments=new ArrayList<KeyMoment>();r.beginArray();while(r.hasNext()){check(cancel);require(momentIds.size()<32768,"SUMMARY_MOMENT_CAP");charge(640);r.beginArray();UUID momentId=uuid(false);TimelineStamp at=stamp(false);Long round=nullableLong();MomentKind kind=en(MomentKind.class);Quality quality=en(Quality.class);var sources=provenance();Long until=nullableLong(),source=nullableLong();var values=new HashMap<String,Double>();r.beginObject();while(r.hasNext()){require(values.size()<16,"SUMMARY_MOMENT_NUMBERS");String key=r.nextName();validText(key,64);require(!values.containsKey(key),"SUMMARY_DUPLICATE");strings(key);charge(128);values.put(key,number());}r.endObject();String note=text(4096);strings(note);r.endArray();var moment=new KeyMoment(momentId,at,round,kind,quality,sources,until,source,values,note);require(momentIds.add(momentId)&&at.timeUs()>=start.timeUs()&&at.timeUs()<=end.timeUs()&&(until==null||until<=end.timeUs())&&(source==null||source<=end.eventSeq())&&(kind==MomentKind.MANUAL||at.eventSeq()<=end.eventSeq()),"SUMMARY_MOMENT");if(retained!=null)moments.add(moment);}r.endArray();
            r.beginArray();require(id.equals(uuid(false))&&self.equals(uuid(false))&&start.equals(stamp(false)),"SUMMARY_ARCHIVE_IDENTITY");AnalyticsConfig config=config();var latency=retained==null?null:new ParticipantLatency.Builder(self);int events=0;TimelineStamp previous=null;r.beginArray();while(r.hasNext()){check(cancel);require(events++<config.maxEvents(),"SUMMARY_EVENT_CAP");r.beginArray();TimelineStamp at=stamp(false);Long round=nullableLong();Quality quality=en(Quality.class);Provenance source=en(Provenance.class);String sourceId=text(256);Observation data=observation();r.endArray();var event=new ObservedEvent(at,round,data,quality,source,sourceId);if(latency!=null&&latency.accept(event))charge(256);require(at.timeUs()>=start.timeUs()&&at.timeUs()<=end.timeUs()&&at.eventSeq()<=end.eventSeq()&&at.clientTickSeq()<=end.clientTickSeq()&&(previous==null||at.timeUs()>=previous.timeUs()&&at.eventSeq()>previous.eventSeq()&&at.clientTickSeq()>=previous.clientTickSeq()),"SUMMARY_EVENT_ORDER");previous=at;}r.endArray();require(end.equals(stamp(false))&&outcome==en(Outcome.class)&&reason.equals(text(256)),"SUMMARY_ARCHIVE_COMPLETION");stamp(true);r.endArray();r.endArray();r.endObject();require(r.peek()==JsonToken.END_DOCUMENT,"SUMMARY_TRAILING");check(cancel);
            return retained==null?null:new SummaryProjection(id,self,start,end,outcome,reason,version,metrics,rounds,moments,partial,latency.finish(),config.definitions());
        }
        Map<String,MetricResult> metrics()throws IOException{var keys=new HashSet<String>();var values=new LinkedHashMap<String,MetricResult>();r.beginObject();while(r.hasNext()){require(keys.size()<128,"SUMMARY_METRIC_CAP");charge(768);String key=r.nextName();validText(key,128);require(keys.add(key),"SUMMARY_DUPLICATE");r.beginArray();Double value=nullableDouble(),denominator=nullableDouble();double coverage=number();Quality quality=en(Quality.class);var provenance=provenance();String version=text(128),unit=text(64),method=text(1024);r.endArray();strings(key,version,unit,method);var metric=new MetricResult(value,denominator,coverage,quality,provenance,version,unit,method);if(retained!=null)values.put(key,metric);}r.endObject();return values;}
        AnalyticsConfig config()throws IOException{r.beginArray();r.beginArray();var definitions=new MetricDefinitions(text(128),number(),natural(),natural(),integer(Integer.MAX_VALUE),integer(Integer.MAX_VALUE),integer(1024));r.endArray();int max=integer(262144);boolean keep=bool();var cards=new ArrayList<AnalyticsConfig.CardSelection>();r.beginArray();while(r.hasNext()){require(cards.size()<64,"SUMMARY_CARD_CAP");r.beginArray();cards.add(new AnalyticsConfig.CardSelection(text(64),integer(1024),bool()));r.endArray();}r.endArray();r.endArray();return new AnalyticsConfig(definitions,max,keep,cards);}
        Observation observation()throws IOException{r.beginArray();Observation value=switch(text(64)){
            case "PHYSICAL_CLICK"->new PhysicalClick(en(Button.class),bool());case "ATTACK_ATTEMPT"->new AttackAttempt(uuid(true),nullableDouble(),nullableDouble(),nullableEnum(DistanceFormula.class),bool());case "SWING"->new Swing(en(Hand.class));
            case "HIT_EVIDENCE"->new HitEvidence(nullableLong(),uuid(true),uuid(true),en(HitOutcome.class),nullableDouble(),nullableBoolean());case "SELF_HEALTH"->new SelfHealth(number(),number(),number());case "DAMAGE_OBSERVED"->new DamageObserved(uuid(true),uuid(true),nullableDouble());
            case "CRITICAL_OBSERVED"->new CriticalObserved(uuid(true),uuid(true),bool());case "PING_SAMPLE"->new PingSample(integer(Integer.MAX_VALUE));case "PARTICIPANT_PING"->new ParticipantPing(uuid(false),text(128),integer(Integer.MAX_VALUE));case "SELF_LIFE"->new SelfLife(bool(),bool());case "SPATIAL_BOUNDARY"->new SpatialBoundary(uuid(true));
            case "BOUNDARY"->new Boundary(en(BoundaryKind.class),en(Outcome.class),text(256));case "COVERAGE_GAP"->new CoverageGap(text(256));case "COLLECTION_STATE"->new CollectionState(bool(),nullableLong(),nullableLong());default->throw new IOException("SUMMARY_OBSERVATION_KIND");};r.endArray();return value;}
        TimelineStamp stamp(boolean nullable)throws IOException{if(nullable&&nil())return null;r.beginArray();var value=new TimelineStamp(natural(),natural(),natural());r.endArray();return value;}
        Set<Provenance> provenance()throws IOException{var result=EnumSet.noneOf(Provenance.class);r.beginArray();while(r.hasNext())require(result.size()<Provenance.values().length&&result.add(en(Provenance.class)),"SUMMARY_PROVENANCE");r.endArray();return result;}
        void field(String name)throws IOException{require(r.hasNext()&&r.nextName().equals(name),"SUMMARY_FIELD");}
        String text(int maximum)throws IOException{require(r.peek()==JsonToken.STRING,"SUMMARY_STRING");String value=r.nextString();validText(value,maximum);return value;}
        void validText(String value,int maximum)throws IOException{require(value.length()<=maximum&&StandardCharsets.UTF_8.newEncoder().canEncode(value)&&value.getBytes(StandardCharsets.UTF_8).length<=maximum,"SUMMARY_STRING_LIMIT");}
        long natural()throws IOException{require(r.peek()==JsonToken.NUMBER,"SUMMARY_INTEGER");String value=r.nextString();require(value.matches("0|[1-9][0-9]{0,18}"),"SUMMARY_INTEGER");try{return Long.parseLong(value);}catch(NumberFormatException failure){throw new IOException("SUMMARY_INTEGER",failure);}}
        int integer(int maximum)throws IOException{long value=natural();require(value<=maximum,"SUMMARY_COUNT");return(int)value;}
        double number()throws IOException{require(r.peek()==JsonToken.NUMBER,"SUMMARY_NUMBER");double value;try{value=Double.parseDouble(r.nextString());}catch(NumberFormatException failure){throw new IOException("SUMMARY_NUMBER",failure);}require(Double.isFinite(value),"SUMMARY_NUMBER");return value;}
        boolean nil()throws IOException{if(r.peek()!=JsonToken.NULL)return false;r.nextNull();return true;}boolean bool()throws IOException{require(r.peek()==JsonToken.BOOLEAN,"SUMMARY_BOOLEAN");return r.nextBoolean();}
        Long nullableLong()throws IOException{return nil()?null:natural();}Double nullableDouble()throws IOException{return nil()?null:number();}Boolean nullableBoolean()throws IOException{return nil()?null:bool();}
        UUID uuid(boolean nullable)throws IOException{if(nullable&&nil())return null;String value=text(36);try{UUID id=UUID.fromString(value);require(id.toString().equals(value),"SUMMARY_UUID");return id;}catch(IllegalArgumentException failure){throw new IOException("SUMMARY_UUID",failure);}}
        <T extends Enum<T>>T en(Class<T> type)throws IOException{try{return Enum.valueOf(type,text(64));}catch(IllegalArgumentException failure){throw new IOException("SUMMARY_ENUM",failure);}}<T extends Enum<T>>T nullableEnum(Class<T> type)throws IOException{return nil()?null:en(type);}
    }
    private static final class Guard extends FilterReader {
        boolean string,escaped;int stringChars,numberChars,depth;
        Guard(Reader reader){super(reader);}
        void inspect(int c)throws IOException{if(c<0)return;if(string){require(++stringChars<=32768,"SUMMARY_TOKEN_LIMIT");if(escaped){escaped=false;return;}if(c=='\\'){escaped=true;return;}if(c=='\"')string=false;return;}if(c=='\"'){string=true;stringChars=numberChars=0;return;}if(c=='['||c=='{')require(++depth<=16,"SUMMARY_DEPTH");else if(c==']'||c=='}')require(--depth>=0,"SUMMARY_DEPTH");if(c>='0'&&c<='9'||c=='-'||c=='+'||c=='.'||c=='e'||c=='E')require(++numberChars<=64,"SUMMARY_NUMBER_LIMIT");else numberChars=0;}
        @Override public int read()throws IOException{int c=super.read();inspect(c);return c;}
        @Override public int read(char[] chars,int offset,int length)throws IOException{int count=super.read(chars,offset,length);for(int i=0;i<count;i++)inspect(chars[offset+i]);return count;}
    }
}
