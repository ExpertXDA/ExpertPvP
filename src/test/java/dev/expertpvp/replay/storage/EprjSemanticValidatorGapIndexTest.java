package dev.expertpvp.replay.storage;

import dev.expertpvp.replay.model.EprjModel.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

final class EprjSemanticValidatorGapIndexTest {
    private static final SectionPos POS=new SectionPos(0,4,0);
    private static final SectionRef SECTION=new SectionRef(1,POS,1);

    @Test void indexedGapScopesKeepOriginalBaselineBoundaries()throws Exception{
        for(GapScope scope:List.of(GapScope.ALL,GapScope.EPOCH,GapScope.SECTION))try(var fixture=new Fixture()){
            fixture.events(FrameType.GAP,List.of(fixture.gap(scope,100,200L,200)));
            fixture.events(FrameType.SECTION_STATE,List.of(fixture.known(200,200,200)));
            EprjException rejected=assertThrows(EprjException.class,()->fixture.events(FrameType.SECTION_STATE,List.of(fixture.known(199,199,201))));
            assertTrue(rejected.getMessage().contains("Section baseline retroactively covers a gap"));
        }
    }

    @Test void openEndedGapKeepsEstablishedPostStartBaselineRule()throws Exception{
        try(var fixture=new Fixture()){
            fixture.events(FrameType.GAP,List.of(fixture.gap(GapScope.SECTION,100,null,100)));
            fixture.events(FrameType.SECTION_STATE,List.of(fixture.known(101,101,101)));
            assertEquals(4,fixture.validator.eventCount());
        }
    }

    @Test void maximumGapHistoryAndEventBatchRetainCheckpointSemantics()throws Exception{
        try(var fixture=new Fixture()){
            List<TimedEvent> gaps=new ArrayList<>(1024);
            for(int i=0;i<1024;i++)gaps.add(fixture.gap(GapScope.SECTION,i+1,i+2L,2000));
            fixture.events(FrameType.GAP,gaps);
            List<TimedEvent> states=new ArrayList<>(8192);SectionState last=null;
            for(int i=0;i<8192;i++){TimedEvent event=fixture.known(2000,2000,2000);states.add(event);last=(SectionState)event.event();}
            fixture.events(FrameType.SECTION_STATE,states);
            List<GapEvent> history=gaps.stream().map(event->(GapEvent)event.event()).toList();
            fixture.append(FrameType.CHECKPOINT,new Checkpoint(new Stamp(2000,fixture.lastEventSeq(),fixture.lastEventSeq()),fixture.epoch,1L,
                List.of(last),List.of(),List.of(),List.of(),history));
            assertEquals(2+1024+8192,fixture.validator.eventCount());
        }
    }

    private static final class Fixture implements AutoCloseable {
        private final ByteBudget budget=new ByteBudget(EprjLimits.DEFAULT.managedBytes());
        final EprjSemanticValidator validator=new EprjSemanticValidator(EprjLimits.DEFAULT,budget);
        final EpochBegin epoch=new EpochBegin(1,"minecraft:overworld",0,64,0,Reason.MATCH_START,1L);
        private long frameSequence,offset=64,nextEventSeq=1;
        Fixture()throws Exception{
            append(FrameType.META,new Meta(CodecBoundsTest.META));
            append(FrameType.BLOCK_DICTIONARY,new BlockDictionary(List.of(new BlockDefinition(1,"minecraft:air",Map.of()))));
            append(FrameType.SECTION_PAGE,new SectionPages(List.of(new SectionPage(1,List.of(1),0,Bytes.EMPTY,KnownMaskMode.FULL,
                Bytes.EMPTY,Bytes.EMPTY,Bytes.EMPTY,null,List.of(),Bytes.EMPTY))));
            events(FrameType.EPOCH_BEGIN,List.of(timed(0,epoch)));
            events(FrameType.SECTION_STATE,List.of(known(0,0,0)));
        }
        TimedEvent gap(GapScope scope,long start,Long end,long eventTime){
            GapEvent gap=switch(scope){
                case ALL->new GapEvent(scope,null,null,null,start,end,null,null,Reason.EVENT_OVERFLOW,Quality.PARTIAL);
                case EPOCH->new GapEvent(scope,1L,null,null,start,end,null,null,Reason.EVENT_OVERFLOW,Quality.PARTIAL);
                case SECTION->new GapEvent(scope,null,SECTION,null,start,end,null,null,Reason.EVENT_OVERFLOW,Quality.PARTIAL);
                case TRACK->throw new IllegalArgumentException("Track gaps do not constrain section baselines");
            };
            return timed(eventTime,gap);
        }
        TimedEvent known(long captureTime,long coverageStart,long eventTime){
            long sequence=nextEventSeq++;
            return new TimedEvent(new Stamp(eventTime,sequence,sequence),new SectionState(1,POS,1,1,captureTime,sequence,
                coverageStart,null,Coverage.KNOWN,Reason.UNSPECIFIED,0));
        }
        private TimedEvent timed(long time,Event event){long sequence=nextEventSeq++;return new TimedEvent(new Stamp(time,sequence,sequence),event);}
        void events(FrameType type,List<TimedEvent> events)throws Exception{append(type,new EventBatch(type,events));}
        void append(FrameType type,Payload payload)throws Exception{
            validator.accept(new Frame(frameSequence++,0,type,true,payload),offset,32);offset+=32;
        }
        long lastEventSeq(){return nextEventSeq-1;}
        @Override public void close(){validator.close();assertEquals(0,budget.used());}
    }
}
