package dev.expertpvp.modules;

import dev.expertpvp.analytics.*;
import dev.expertpvp.analytics.AnalyticsModel.*;
import dev.expertpvp.replay.storage.ByteBudget;
import dev.expertpvp.timeline.TimelineStamp;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

class StoredSummaryProjectionReaderTest {
    @TempDir Path temp;
    private static final UUID SOURCE=new UUID(0,1),SELF=new UUID(0,2);
    private static final String START="{\"schema\":1,\"summary\":[\""+SOURCE+"\",\""+SELF+"\",[0,1,0],";
    private String literal(int events,String metric,String observation){
        long end=events+1;String stamp="["+end+","+(end+1)+","+end+"]";
        var text=new StringBuilder(START).append(stamp).append(",\"WIN\",\"OBSERVED\",\"literal.metrics/1\",false,").append(metric).append(",[],[],[\"").append(SOURCE).append("\",\"").append(SELF).append("\",[0,1,0],[[\"expertpvp.metrics/1\",0.9,3000000,2000000,50,150,2],262144,true,[]],[");
        for(int i=0;i<events;i++){if(i!=0)text.append(',');text.append("[[").append(i+1).append(',').append(i+2).append(',').append(i+1).append("],1,\"OBSERVED\",\"CLIENT_INPUT\",\"fixture\",").append(observation).append(']');}
        return text.append("],").append(stamp).append(",\"WIN\",\"OBSERVED\",null]]}").toString();
    }
    private Path write(String text)throws IOException{Path file=temp.resolve(SOURCE+".combat.json");Files.writeString(file,text,StandardCharsets.UTF_8);return file;}
    private byte[] digest(Path file)throws Exception{return MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file));}
    @Test void actualSavedSummaryProjectionPreservesEveryDisplayFieldAndSourceBytes()throws Exception{
        var collector=new AnalyticsCollector(SOURCE,SELF,new TimelineStamp(0,1,0),AnalyticsConfig.defaults());collector.resume(new TimelineStamp(0,1,0),1L,0L);
        collector.accept(new ObservedEvent(new TimelineStamp(10,2,1),1L,new Boundary(BoundaryKind.ROUND_START,Outcome.UNKNOWN,"OBSERVED"),Quality.OBSERVED,Provenance.SERVER_PROFILE,"fixture.round"));
        collector.accept(new ObservedEvent(new TimelineStamp(20,3,2),1L,new SelfHealth(7,20,2),Quality.OBSERVED,Provenance.CLIENT_OBSERVED,"fixture.health"));
        collector.accept(new ObservedEvent(new TimelineStamp(30,4,3),1L,new Boundary(BoundaryKind.ROUND_END,Outcome.WIN,"OBSERVED"),Quality.OBSERVED,Provenance.SERVER_PROFILE,"fixture.round"));
        MatchSummary expected=collector.finish(new TimelineStamp(40,5,4),Outcome.WIN,"OBSERVED");
        try(var store=new MatchSummaryStore(temp)){store.persist(expected).get(10,TimeUnit.SECONDS);}
        Path file=temp.resolve(SOURCE+".combat.json");byte[] before=digest(file);var budget=new ByteBudget(96L*1024*1024);var reader=new StoredSummaryProjectionReader(budget);
        var projection=reader.read(file,SOURCE,()->false);var actual=projection.view();assertInstanceOf(StoredSummaryProjectionReader.SummaryProjection.class,actual);
        assertEquals(expected.matchId(),actual.matchId());assertEquals(expected.selfId(),actual.selfId());assertEquals(expected.start(),actual.start());assertEquals(expected.end(),actual.end());assertEquals(expected.outcome(),actual.outcome());assertEquals(expected.reason(),actual.reason());assertEquals(expected.metricVersion(),actual.metricVersion());assertEquals(expected.partial(),actual.partial());assertEquals(expected.metrics(),actual.metrics());assertEquals(expected.rounds(),actual.rounds());assertEquals(expected.moments(),actual.moments());
        assertEquals(Files.size(file),projection.sourceBytes());assertEquals(HexFormat.of().formatHex(before),projection.sha256());assertTrue(budget.used()>0);projection.close();projection.close();assertEquals(0,budget.used());assertThrows(IllegalStateException.class,projection::view);assertArrayEquals(before,digest(file));
    }
    @Test void hundredThousandArchiveEventsAreValidatedWithoutRetainingThem()throws Exception{
        Path file=write(literal(100_000,"{\"literal\":[7.0,20.0,0.5,\"PARTIAL\",[\"CLIENT_OBSERVED\"],\"literal.metrics/1\",\"HP\",\"Observed own health\"]}","[\"PHYSICAL_CLICK\",\"LEFT\",true]"));
        var budget=new ByteBudget(96L*1024*1024);try(var result=new StoredSummaryProjectionReader(budget).read(file,SOURCE,()->false)){assertEquals(7.0,result.view().metrics().get("literal").value());assertTrue(result.view().moments().isEmpty());assertTrue(result.view().rounds().isEmpty());assertTrue(budget.used()<65536,"Archive events must not remain charged or reachable");assertTrue(budget.peak()<9L*1024*1024,"One-event streaming validation has bounded temporary storage");}assertEquals(0,budget.used());
    }
    @Test void archiveTailIsStrictlyValidatedRatherThanSkipped()throws Exception{
        var budget=new ByteBudget(96L*1024*1024);String valid=literal(2,"{}","[\"PHYSICAL_CLICK\",\"LEFT\",true]");
        for(String bad:List.of(valid.replace("[2,3,2],1","[2,2,2],1"),valid.replace("PHYSICAL_CLICK","java.lang.Runtime"),valid.replace("\"schema\":1","\"schema\":2"),valid+"{}",valid.replace("\"schema\":1","\"schema\":1,\"schema\":1"),valid.replace("[3,4,3],\"WIN\",\"OBSERVED\",null","[3,4,3],\"LOSS\",\"OBSERVED\",null"))){Path file=write(bad);byte[] before=digest(file);assertThrows(IOException.class,()->new StoredSummaryProjectionReader(budget).read(file,SOURCE,()->false));assertEquals(0,budget.used());assertArrayEquals(before,digest(file));}
    }
    @Test void utf8IdentityTokensCancellationAndMemoryAdmissionFailWithoutLeaking()throws Exception{
        var budget=new ByteBudget(96L*1024*1024);Path file=write(literal(1,"{}","[\"SWING\",\"OFF\"]"));var reader=new StoredSummaryProjectionReader(budget);
        assertThrows(IOException.class,()->reader.read(file,SOURCE,()->true));assertEquals(0,budget.used());assertThrows(IOException.class,()->reader.read(file,SELF,()->false));
        var tiny=new ByteBudget(1024);assertThrows(IOException.class,()->new StoredSummaryProjectionReader(tiny).read(file,SOURCE,()->false));assertEquals(0,tiny.used());
        Files.write(file,new byte[]{(byte)0xc0,(byte)0x80});assertThrows(IOException.class,()->reader.read(file,SOURCE,()->false));assertEquals(0,budget.used());
        write(START+"\""+"x".repeat(100_000)+"\"]}");assertThrows(IOException.class,()->reader.read(file,SOURCE,()->false));assertEquals(0,budget.used());
    }
    @Test void borrowedValidationDoesNotCloseItsInputAndRejectsWrongSource()throws Exception{
        var budget=new ByteBudget(96L*1024*1024);var closed=new boolean[1];var input=new ByteArrayInputStream(literal(3,"{}","[\"SWING\",\"MAIN\"]").getBytes(StandardCharsets.UTF_8)){@Override public void close(){closed[0]=true;}};
        StoredSummaryProjectionReader.validateStream(SOURCE,input,budget,()->false);assertFalse(closed[0]);assertEquals(-1,input.read());assertEquals(0,budget.used());
        assertThrows(IOException.class,()->StoredSummaryProjectionReader.validateStream(SELF,new ByteArrayInputStream(literal(0,"{}","[]").getBytes(StandardCharsets.UTF_8)),budget,()->false));assertEquals(0,budget.used());
    }
    @Test void oversizedAndLinkedFilesAreRejectedWithoutFollowingThem()throws Exception{
        Path file=write(literal(0,"{}","[]"));var budget=new ByteBudget(96L*1024*1024);var reader=new StoredSummaryProjectionReader(budget);
        try(var channel=java.nio.channels.FileChannel.open(file,StandardOpenOption.WRITE)){channel.position(32L*1024*1024);channel.write(java.nio.ByteBuffer.wrap(new byte[]{0}));}assertThrows(IOException.class,()->reader.read(file,SOURCE,()->false));assertEquals(0,budget.used());
        Files.delete(file);Path outside=temp.resolve("original.json");Files.writeString(outside,literal(0,"{}","[]"));try{Files.createSymbolicLink(file,outside);}catch(UnsupportedOperationException|FileSystemException denied){return;}assertThrows(IOException.class,()->reader.read(file,SOURCE,()->false));assertTrue(Files.isRegularFile(outside));assertEquals(0,budget.used());
    }
}
