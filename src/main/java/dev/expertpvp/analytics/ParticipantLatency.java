package dev.expertpvp.analytics;

import dev.expertpvp.timeline.TimelineStamp;
import java.util.*;
import static dev.expertpvp.analytics.AnalyticsModel.*;

/** Bounded post-fight projection of actual latency update events. */
public final class ParticipantLatency {
    public static final int MAX_PLAYERS=16, MAX_POINTS=8192;
    public record Point(TimelineStamp stamp, Long round, int segment, int ms, Quality quality, Provenance source) { }
    public record Series(UUID id,String name,List<Point> points) {
        public Series {points=List.copyOf(points);}
    }
    public record Metrics(double mean,double median,int minimum,int maximum,int p95,Double jitter,
                          Integer spikes,Integer largestSpike,Long highUs,Double highFraction,double coverage,int samples) { }

    public static final class Builder {
        private record Samples(String name,List<Point> points) { }
        private final UUID self;
        private final Map<UUID,Samples> series=new LinkedHashMap<>();
        private int points,segment;
        public Builder(UUID self) { this.self=self; }
        public boolean accept(ObservedEvent event) {
            Observation data=event.data();
            if(data instanceof CoverageGap || data instanceof CollectionState
                || data instanceof Boundary b && (b.kind()==BoundaryKind.LEVEL_CHANGE||b.kind()==BoundaryKind.CONFLICT||b.kind()==BoundaryKind.UNKNOWN)){
                segment++;
                return false;
            }
            UUID id; String name; int ms;
            if(data instanceof PingSample ping){id=self;name="";ms=ping.milliseconds();}
            else if(data instanceof ParticipantPing ping){id=ping.participant();name=ping.name();ms=ping.milliseconds();}
            else return false;
            if(points>=MAX_POINTS || !series.containsKey(id)&&series.size()>=MAX_PLAYERS)return false;
            series.computeIfAbsent(id,key->new Samples(name,new ArrayList<>())).points().add(
                new Point(event.stamp(),event.roundId(),segment,ms,event.quality(),event.provenance()));
            points++;
            return true;
        }
        public List<Series> finish(){
            return series.entrySet().stream().map(entry->new Series(entry.getKey(),entry.getValue().name(),entry.getValue().points())).toList();
        }
    }

    private ParticipantLatency() { }
    public static List<Series> project(UUID self,List<ObservedEvent> events) {
        var builder=new Builder(self);
        events.forEach(builder::accept);
        return builder.finish();
    }
    public static boolean adjacent(Point a,Point b,MetricDefinitions rules) {
        long gap=b.stamp().timeUs()-a.stamp().timeUs();
        return gap>0&&gap<=rules.pingMaxGapUs()&&sameCoverage(a,b);
    }

    public static boolean sameCoverage(Point a,Point b){
        return a.segment()==b.segment()&&Objects.equals(a.round(),b.round())
            &&a.quality()!=Quality.UNKNOWN&&b.quality()!=Quality.UNKNOWN;
    }

    public static Series forRound(Series series,RoundSummary round){
        if(series==null||round==null)return series;
        var points=series.points().stream().filter(p->{
            long time=p.stamp().timeUs();
            return time>=round.startUs()&&time<=round.endUs()
                &&(p.round()==null?time<round.endUs():p.round()==round.roundId());
        }).toList();
        return new Series(series.id(),series.name(),points);
    }

    public static Point nearestSample(Series series,long time,Point anchor){
        if(series==null)return null;
        Point closest=null;
        long distance=Long.MAX_VALUE;
        for(Point p:series.points()){
            if(p.quality()==Quality.UNKNOWN||anchor!=null&&!sameCoverage(anchor,p))continue;
            long offset=Math.abs(p.stamp().timeUs()-time);
            if(offset<distance){closest=p;distance=offset;}
        }
        return closest;
    }
    public static Metrics metrics(List<Point> points,long duration,MetricDefinitions rules){
        if(points.isEmpty())return null;
        int[] sorted=points.stream().mapToInt(Point::ms).sorted().toArray();
        int n=sorted.length;
        long observed=0, high=0, highRun=0, differences=0;
        int comparable=0, spikes=0, largest=0, consecutive=1;
        for(int i=1;i<n;i++){
            Point a=points.get(i-1),b=points.get(i);
            if(!adjacent(a,b,rules)){
                if(consecutive>=rules.minimumHighPingSamples())high+=highRun;
                consecutive=1;highRun=0;
                continue;
            }
            long interval=b.stamp().timeUs()-a.stamp().timeUs();
            long delta=(long)b.ms()-a.ms();
            differences+=Math.abs(delta);
            if(delta>=rules.pingSpikeDeltaMs()){spikes++;largest=Math.max(largest,(int)delta);}
            observed+=interval;comparable++;
            if(a.ms()>=rules.highPingThresholdMs()&&b.ms()>=rules.highPingThresholdMs()){
                highRun+=interval;consecutive++;
            } else {
                if(consecutive>=rules.minimumHighPingSamples())high+=highRun;
                consecutive=1;highRun=0;
            }
        }
        if(consecutive>=rules.minimumHighPingSamples())high+=highRun;
        double coverage=duration<=0?0:Math.min(1,observed/(double)duration);
        return new Metrics(Arrays.stream(sorted).average().orElseThrow(),((long)sorted[(n-1)/2]+sorted[n/2])/2d,
            sorted[0],sorted[n-1],sorted[(int)Math.ceil(n*.95)-1],comparable==0?null:differences/(double)comparable,
            comparable==0?null:spikes,spikes==0?null:largest,high>0?high:null,coverage>=.6&&high>0?high/(double)duration:null,coverage,n);
    }
}
