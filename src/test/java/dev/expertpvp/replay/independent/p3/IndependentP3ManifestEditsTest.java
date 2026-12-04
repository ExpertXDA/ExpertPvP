package dev.expertpvp.replay.independent.p3;

import dev.expertpvp.modules.*;
import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.storage.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import static dev.expertpvp.modules.MatchManifest.*;
import static org.junit.jupiter.api.Assertions.*;

/** Real immutable EPRJ inputs; grouping edits are independently expected sidecar references only. */
final class IndependentP3ManifestEditsTest {
    @TempDir Path directory;
    private record Source(Path file,MatchManifest manifest,List<TimedEvent> events,byte[] hash){ }
    private Source source(int seed,int rounds)throws Exception{
        UUID recording=new UUID(7,seed),match=new UUID(11,seed);Path file=directory.resolve(recording+".eprj");
        List<TimedEvent> events=new ArrayList<>();long sequence=1;events.add(new TimedEvent(new Stamp(0,sequence++,0),new EpochBegin(1,"minecraft:overworld",0,64,0,Reason.MATCH_START,null)));
        events.add(boundary(0,sequence++,MatchSignal.MATCH_START,match,null,Outcome.UNKNOWN));List<RoundRef> references=new ArrayList<>();long end=0;
        for(int round=1;round<=rounds;round++){long start=round*10_000L;end=start+5000;events.add(boundary(start,sequence++,MatchSignal.ROUND_START,match,(long)round,Outcome.UNKNOWN));events.add(boundary(end,sequence++,MatchSignal.ROUND_END,match,(long)round,Outcome.WIN));references.add(new RoundRef(match,round,start,end,"WIN","independent-p3",7));}
        end+=1000;events.add(boundary(end,sequence++,MatchSignal.MATCH_END,match,null,Outcome.WIN));
        String meta="{\"gameVersion\":\"1.21.11\",\"modVersion\":\"0.3.0-alpha.1\",\"formatFeatures\":[\"payload-schema-1\"],\"dictionaryVersion\":1,\"capturePolicy\":\"CLIENT_OBSERVED_BOUNDED\",\"privacyFlags\":{\"recordChat\":false,\"recordTokens\":false,\"recordHiddenInventories\":false,\"uploadTelemetry\":false}}";
        try(var writer=new EprjJournalWriter(file,new Header(recording,0,774,1),EprjLimits.DEFAULT)){
            writer.append(new Frame(0,0,FrameType.META,true,new Meta(meta)));writer.append(new Frame(1,0,FrameType.EPOCH_BEGIN,true,new EventBatch(FrameType.EPOCH_BEGIN,List.of(events.getFirst()))));writer.append(new Frame(2,0,FrameType.MATCH_ROUND_EVENTS,true,new EventBatch(FrameType.MATCH_ROUND_EVENTS,events.subList(1,events.size()))));writer.commit(Reason.MANUAL);
        }
        var segment=new SegmentRef(recording,match,file.getFileName().toString(),0,end,1,sequence-1,false,"OBSERVED");
        return new Source(file,new MatchManifest(new UUID(13,seed),1,"SOURCE",references,List.of(segment),false,"OBSERVED"),read(file),hash(file));
    }
    private static TimedEvent boundary(long time,long sequence,MatchSignal signal,UUID match,Long round,Outcome outcome){return new TimedEvent(new Stamp(time,sequence,0),new MatchRoundEvent(signal,match,round,1L,"independent-p3",7,"literal-rule",SignalSource.MANUAL,1,List.of(new Participant(P3LifecycleFixture.SELF,null,"Self")),outcome,Reason.MANUAL));}
    private static List<TimedEvent> read(Path file)throws Exception{List<TimedEvent> events=new ArrayList<>();try(var reader=new EprjJournalReader(file,EprjLimits.DEFAULT)){assertEquals(EprjJournalReader.Status.READY,reader.status());for(int n=0;n<reader.frameCount();n++)if(reader.readFrame(n).payload() instanceof EventBatch batch)events.addAll(batch.events());}return List.copyOf(events);}
    private static byte[] hash(Path file)throws Exception{return MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file));}
    private static void unchanged(Source source)throws Exception{assertArrayEquals(source.hash(),hash(source.file()));assertEquals(source.events(),read(source.file()));}

    @Test @Timeout(20) void match12_mergeUsesOrderedOriginalReferencesAndLeavesActualFilesAndEventIdsUntouched()throws Exception{
        var first=source(1,2);var second=source(2,1);var merged=MatchManifestEdits.merge(List.of(second.manifest(),first.manifest()));
        assertNotEquals(first.manifest().viewId(),merged.viewId());assertNotEquals(second.manifest().viewId(),merged.viewId());assertTrue(merged.revision()>1);assertEquals("MANUAL_MERGE",merged.operation());
        assertEquals(List.of(second.manifest().rounds().getFirst(),first.manifest().rounds().get(0),first.manifest().rounds().get(1)),merged.rounds());assertEquals(List.of(second.manifest().segments().getFirst(),first.manifest().segments().getFirst()),merged.segments());
        unchanged(first);unchanged(second);assertThrows(IllegalArgumentException.class,()->MatchManifestEdits.merge(List.of(first.manifest(),first.manifest())));
    }

    @Test @Timeout(20) void match13_splitSelectsProperNonemptyRoundSubsetWithoutSlicingOrRewritingThePhysicalJournal()throws Exception{
        var source=source(3,3);var original=source.manifest();var split=MatchManifestEdits.split(original,Set.of(original.rounds().get(1).key()));
        assertEquals(2,split.size());assertEquals(List.of(original.rounds().get(1)),split.get(0).rounds());assertEquals(List.of(original.rounds().get(0),original.rounds().get(2)),split.get(1).rounds());
        assertNotEquals(split.get(0).viewId(),split.get(1).viewId());for(var view:split){assertNotEquals(original.viewId(),view.viewId());assertEquals(original.revision()+1,view.revision());assertEquals(original.segments(),view.segments());}
        unchanged(source);assertThrows(IllegalArgumentException.class,()->MatchManifestEdits.split(original,Set.of()));assertThrows(IllegalArgumentException.class,()->MatchManifestEdits.split(original,new HashSet<>(original.rounds().stream().map(RoundRef::key).toList())));
    }
}
