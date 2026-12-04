package dev.expertpvp.test;

import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.playback.SceneMaterializer;
import dev.expertpvp.replay.storage.*;
import java.nio.file.*;
import java.util.*;

/** Explicit QA synthetic seek tape: own P4 fixture plus20s at1000 block events/s and2s checkpoints. */
public final class ReplayP6SeekFixture {
    public static final UUID ID=UUID.fromString("d8abfc61-6660-4500-a267-866eb410ae73");
    public record Result(Path file,long additionalBlockEvents,int blockEventsPerSecond,int checkpointCount,long endUs){}
    private final Map<Long,SectionPage> pages=new HashMap<>();private long frame,page=100_000;
    private EprjJournalWriter writer;private final SceneMaterializer scene=new SceneMaterializer(pages::get);private int checkpoints;
    private void append(FrameType type,long time,Payload payload)throws Exception{writer.append(new Frame(frame++,time,type,true,payload));}
    private void checkpoint()throws Exception{
        var exported=scene.exportCheckpoint(section->{try{var packed=EprjWire.pageWithDigest(SceneMaterializer.packPage(section,++page));pages.put(packed.pageId(),packed);return packed;}catch(EprjException failure){throw new java.io.UncheckedIOException(failure);}});
        var cp=exported.checkpoint();for(var packed:exported.materializedPages())append(FrameType.SECTION_PAGE,cp.stamp().timeUs(),new SectionPages(List.of(packed)));
        append(FrameType.CHECKPOINT,cp.stamp().timeUs(),cp);checkpoints++;
    }
    public static Result write(Path directory,ReplayP4SyntheticRecording.Fixture base)throws Exception{return new ReplayP6SeekFixture().build(directory,base);}
    private Result build(Path directory,ReplayP4SyntheticRecording.Fixture base)throws Exception{
        Files.createDirectories(directory);Path file=directory.resolve(ID+".eprj");
        try(var input=new EprjJournalReader(base.file(),EprjLimits.DEFAULT);var output=new EprjJournalWriter(file,new Header(ID,0,774,1),EprjLimits.DEFAULT)){
            writer=output;long nextCheckpoint=2_000_000;
            for(int n=0;n<input.frameCount();n++){
                var value=input.readFrame(n);if(value.type()==FrameType.FINAL_INDEX||value.type()==FrameType.FOOTER)continue;
                if(value.payload() instanceof SectionPages definitions)definitions.pages().forEach(packed->pages.put(packed.pageId(),packed));
                append(value.type(),value.baseTimeUs(),value.payload());if(value.payload() instanceof EventBatch events)for(var event:events.events())scene.accept(event);
                long following=n+1<input.frameCount()?input.readFrame(n+1).baseTimeUs():Long.MAX_VALUE;
                if(scene.snapshot().epoch()!=null&&value.baseTimeUs()>=nextCheckpoint&&following>value.baseTimeUs()){checkpoint();nextCheckpoint+=2_000_000;}
            }
            checkpoint();var initial=scene.snapshot();var ref=initial.sections().values().iterator().next().assignment().ref();long sequence=initial.stamp().eventSeq();int state=1;
            for(int tick=1;tick<=400;tick++){
                var batch=new ArrayList<TimedEvent>();for(int i=1;i<=50;i++){long time=6_000_000L+(tick-1)*50_000L+i*1_000L;int next=state==1?2:1;var event=new TimedEvent(new Stamp(time,++sequence,120+tick),new BlockChange(ref.epochId(),ref.pos(),ref.incarnationId(),0,state,next,Provenance.USER_MARKER,null));scene.accept(event);batch.add(event);state=next;}
                append(FrameType.BLOCK_EVENTS,batch.getFirst().stamp().timeUs(),new EventBatch(FrameType.BLOCK_EVENTS,batch));if(tick%40==0)checkpoint();
            }
            writer.commit(Reason.MANUAL);
        }
        try(var verification=new EprjJournalReader(file,EprjLimits.DEFAULT)){if(verification.status()!=EprjJournalReader.Status.READY)throw new AssertionError("Seek fixture is not verified READY");}
        return new Result(file,20_000,1000,checkpoints,26_000_000);
    }
}
