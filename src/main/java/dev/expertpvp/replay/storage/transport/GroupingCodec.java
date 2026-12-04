package dev.expertpvp.replay.storage.transport;

import com.google.gson.stream.*;
import dev.expertpvp.modules.MatchManifest;
import dev.expertpvp.analytics.AnalyticsModel.Outcome;
import java.io.*;
import java.nio.charset.*;
import java.util.*;
import static dev.expertpvp.replay.storage.transport.TransportModel.*;
import static dev.expertpvp.replay.storage.transport.TransportJson.*;
import static dev.expertpvp.replay.storage.transport.TransportIo.require;

/** Own schema1 grouping metadata; positional refs carry UUIDs, never extraction paths. */
final class GroupingCodec {
    private static final String PRIVATE_REASON="Names, host and free text hidden; summary and note files omitted; UUIDs and raw combat telemetry (ping, clicks, hits, damage, health, cooldowns, distance and timing) remain reconstructable";
    private static final String LEGACY_PRIVATE_REASON="Names, host and marker text hidden; UUIDs remain linkable";
    private GroupingCodec(){}
    static byte[] encode(Grouping grouping)throws IOException{
        var bytes=new ByteArrayOutputStream();OutputStream bounded=new FilterOutputStream(bytes){long written;@Override public void write(int value)throws IOException{if(++written>GROUPING_LIMIT)throw new IOException("BUNDLE_GROUPING_LIMIT");out.write(value);}@Override public void write(byte[] values,int offset,int length)throws IOException{if(length>GROUPING_LIMIT-written)throw new IOException("BUNDLE_GROUPING_LIMIT");out.write(values,offset,length);written+=length;}};
        try(var writer=new JsonWriter(new OutputStreamWriter(bounded,StandardCharsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)))){
            writer.setSerializeNulls(true);var m=grouping.manifest();writer.beginObject().name("schemaVersion").value(1).name("viewId").value(m.viewId().toString()).name("revision").value(m.revision()).name("operation").value(m.operation()).name("privacy").value(grouping.privacy().name()).name("partial").value(m.partial()).name("reason").value(m.reason()).name("rounds").beginArray();
            for(var r:m.rounds()){writer.beginArray().value(r.sourceMatchId().toString()).value(r.roundId()).value(r.startUs());if(r.endUs()==null)writer.nullValue();else writer.value(r.endUs());writer.value(r.outcome()).value(r.profileId()).value(r.profileVersion()).endArray();}
            writer.endArray().name("segments").beginArray();for(var s:m.segments())writer.beginArray().value(s.recordingId().toString()).value(s.sourceMatchId().toString()).value(s.startUs()).value(s.endUs()).value(s.firstEventSeq()).value(s.lastEventSeq()).value(s.partial()).value(s.reason()).endArray();writer.endArray().endObject();
        }
        byte[] encoded=bytes.toByteArray();decode(new ByteArrayInputStream(encoded));return encoded;
    }
    static Grouping decode(InputStream input)throws IOException{
        try(var r=reader(input)){r.beginObject();field(r,"schemaVersion");require(natural(r)==1,"BUNDLE_GROUPING_SCHEMA","Unsupported grouping schema");field(r,"viewId");UUID id=uuid(r,false);field(r,"revision");long revision=natural(r);field(r,"operation");String operation=text(r,64);field(r,"privacy");Privacy privacy=en(r,Privacy.class);field(r,"partial");boolean partial=bool(r);field(r,"reason");String reason=text(r,1024);field(r,"rounds");var rounds=new ArrayList<MatchManifest.RoundRef>();var sources=new HashSet<UUID>();r.beginArray();
            while(r.hasNext()){require(rounds.size()<MatchManifest.MAX_ROUNDS,"BUNDLE_GROUPING_LIMIT","Round reference cap");r.beginArray();UUID source=uuid(r,false);sources.add(source);require(sources.size()<=MAX_SOURCES,"BUNDLE_GROUPING_LIMIT","Source match cap");long round=natural(r),start=natural(r);Long end=nullableLong(r);String outcome=en(r,Outcome.class).name(),profile=text(r,128);long version=natural(r);require(version<=Integer.MAX_VALUE,"BUNDLE_GROUPING_LIMIT","Profile version overflow");r.endArray();rounds.add(new MatchManifest.RoundRef(source,round,start,end,outcome,profile,(int)version));}
            r.endArray();field(r,"segments");var segments=new ArrayList<MatchManifest.SegmentRef>();r.beginArray();while(r.hasNext()){require(segments.size()<MAX_JOURNALS,"BUNDLE_GROUPING_LIMIT","Segment reference cap");r.beginArray();UUID recording=uuid(r,false),source=uuid(r,false);sources.add(source);require(sources.size()<=MAX_SOURCES,"BUNDLE_GROUPING_LIMIT","Source match cap");long start=natural(r),end=natural(r),first=natural(r),last=natural(r);boolean missing=bool(r);String detail=text(r,512);r.endArray();segments.add(new MatchManifest.SegmentRef(recording,source,recording+".eprj",start,end,first,last,missing,detail));}r.endArray();r.endObject();end(r);return new Grouping(new MatchManifest(id,revision,operation,rounds,segments,partial,reason),privacy);
        }catch(IllegalArgumentException|IllegalStateException failure){throw new IOException("BUNDLE_GROUPING_INVALID",failure);}
    }
    static Grouping privateCopy(Grouping source){return privateCopy(source,PRIVATE_REASON);}
    static boolean isPrivateCopy(Grouping source){return privateCopy(source,PRIVATE_REASON).equals(source)||privateCopy(source,LEGACY_PRIVATE_REASON).equals(source);}
    private static Grouping privateCopy(Grouping source,String reason){var m=source.manifest();var rounds=m.rounds().stream().map(r->new MatchManifest.RoundRef(r.sourceMatchId(),r.roundId(),r.startUs(),r.endUs(),r.outcome(),"hidden",r.profileVersion())).toList();var segments=m.segments().stream().map(s->new MatchManifest.SegmentRef(s.recordingId(),s.sourceMatchId(),s.fileName(),s.startUs(),s.endUs(),s.firstEventSeq(),s.lastEventSeq(),s.partial(),"PRIVATE_EXPORT")).toList();return new Grouping(new MatchManifest(m.viewId(),m.revision(),"PRIVATE_EXPORT",rounds,segments,m.partial(),reason),Privacy.HIDE_NAMES_HOST_TEXT);}
    static Set<UUID> sources(Grouping grouping){var result=new HashSet<UUID>();grouping.manifest().rounds().forEach(r->result.add(r.sourceMatchId()));grouping.manifest().segments().forEach(s->result.add(s.sourceMatchId()));return result;}
}
