package dev.expertpvp.replay.storage;

import dev.expertpvp.replay.model.EprjModel.*;
import java.io.IOException;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import static dev.expertpvp.replay.storage.EprjBinary.require;

/** Worker-side append-only writer. IO/force failure is acknowledged and never returned as READY. */
public final class EprjJournalWriter implements AutoCloseable {
    public enum Status {WRITING,READY,IO_FAILED,QUOTA_REACHED,CLOSED}
    public enum Operation {OPEN,WRITE,FORCE,CLOSE,RENAME,MANIFEST}
    @FunctionalInterface public interface FaultInjector {
        FaultInjector NONE=(operation,path)->{};
        void before(Operation operation,Path path)throws IOException;
    }
    public record CommitResult(Status status,Path journal,Path manifest,Path index,long bytes,long frames,long events){ }
    private final Path target,part,index,indexPart,manifest;
    private final Header header;
    private final EprjLimits limits;
    private final FaultInjector faults;
    private final EprjSemanticValidator validator;
    private final ByteBudget.Reservation scratch;
    private final MessageDigest digest;
    private final EprjJournalIo io;
    private EprjJournalIo.Channel journal,indexSpool;
    private Status status=Status.WRITING;
    private boolean closed;
    private long written,spoolRecords,frames,events,lastTime;
    private Long lastEvent;
    private EpochRange currentEpoch;
    private final Map<Long,Long> openRounds=new LinkedHashMap<>();

    public EprjJournalWriter(Path targetEprj,Header header,EprjLimits limits)throws IOException{this(targetEprj,header,limits,FaultInjector.NONE);}
    public EprjJournalWriter(Path targetEprj,Header header,EprjLimits limits,FaultInjector faults)throws IOException{this(targetEprj,header,limits,faults,new ByteBudget(limits.managedBytes()));}
    public EprjJournalWriter(Path targetEprj,Header header,EprjLimits limits,FaultInjector faults,ByteBudget sharedBudget)throws IOException{
        this(targetEprj,header,limits,faults,sharedBudget,EprjJournalIo.NIO);
    }
    public EprjJournalWriter(Path targetEprj,Header header,EprjLimits limits,FaultInjector faults,ByteBudget sharedBudget,EprjJournalIo io)throws IOException{
        this.io=Objects.requireNonNull(io);
        this.target=EprjPaths.newFile(targetEprj,".eprj");String stem=target.getFileName().toString();stem=stem.substring(0,stem.length()-5);
        this.part=target.resolveSibling(target.getFileName()+".part");this.index=target.resolveSibling(stem+".idx");this.indexPart=target.resolveSibling(stem+".idx.part");this.manifest=target.resolveSibling(stem+".json");
        this.header=Objects.requireNonNull(header);this.limits=Objects.requireNonNull(limits);this.faults=Objects.requireNonNull(faults);
        require(sharedBudget.limit()<=limits.managedBytes(),"Shared budget exceeds managed policy");
        for(Path path:List.of(part,index,indexPart,manifest))EprjPaths.absent(path);
        ByteBudget.Reservation staging=sharedBudget.reserve(4L*1024*1024);
        EprjSemanticValidator state;
        try{state=new EprjSemanticValidator(limits,sharedBudget);}catch(IOException|RuntimeException ex){staging.close();throw ex;}
        scratch=staging;validator=state;
        try{digest=MessageDigest.getInstance("SHA-256");}catch(NoSuchAlgorithmException ex){scratch.close();validator.close();throw new EprjException("SHA256","SHA256 unavailable",ex);}
        try{
            faults.before(Operation.OPEN,part);journal=io.openNew(part,false);
            faults.before(Operation.OPEN,indexPart);indexSpool=io.openNew(indexPart,true);
            writeJournal(EprjWire.encodeHeader(header),true);
            ByteBuffer marker=ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).put(new byte[]{'E','P','I','X',1,0,0,0});marker.flip();writeAll(indexSpool,marker,indexPart);
        }catch(IOException|RuntimeException ex){fail(ex);releaseChannels(ex);scratch.close();validator.close();closed=true;throw ex;}
    }
    public Path targetPath(){return target;} public Path partPath(){return part;} public Path indexPath(){return index;} public Path indexPartPath(){return indexPart;} public Path manifestPath(){return manifest;}
    public Status status(){return status;} public long bytesWritten(){return written;}
    public void append(Frame frame)throws IOException{
        ensureWriting();require(frame.type()!=FrameType.FINAL_INDEX&&frame.type()!=FrameType.FOOTER,"Writer generates its own final index/footer");
        try{appendInternal(frame,true);if(frame.payload() instanceof Checkpoint checkpoint)spool(1,checkpoint.stamp().timeUs(),checkpoint.stamp().eventSeq(),written-lastEncodedLength,checkpoint.currentEpochId());
            if(frame.payload() instanceof EventBatch batch)for(TimedEvent event:batch.events())indexBoundary(event);
        }catch(IOException|RuntimeException ex){fail(ex);throw ex;}
    }
    private int lastEncodedLength;
    private void appendInternal(Frame frame,boolean includeDigest)throws IOException{
        require(frame.sequence()==frames,"Frame sequence must equal next append sequence");
        byte[] bytes=EprjWire.encodeFrame(frame,frame.type()!=FrameType.FOOTER);
        if(frames>=limits.maxFrames())throw new EprjException("FRAME_COUNT","Journal frame count cap");
        if(bytes.length>limits.maxFileBytes()-written)throw new EprjException("FILE_LIMIT","Per-match journal quota reached");
        validator.accept(frame,written,bytes.length);writeJournal(bytes,includeDigest);lastEncodedLength=bytes.length;frames++;
        if(frame.payload() instanceof EventBatch batch)for(TimedEvent event:batch.events()){events++;lastEvent=event.stamp().eventSeq();lastTime=event.stamp().timeUs();}
        if(frame.payload() instanceof Checkpoint checkpoint)lastTime=Math.max(lastTime,checkpoint.stamp().timeUs());
        lastTime=Math.max(lastTime,frame.baseTimeUs());
    }
    private void indexBoundary(TimedEvent timed)throws IOException{
        if(timed.event() instanceof EpochBegin epoch){if(currentEpoch!=null)spool(3,currentEpoch.epochId(),currentEpoch.startUs(),timed.stamp().timeUs(),0);currentEpoch=new EpochRange(epoch.epochId(),timed.stamp().timeUs(),null);}
        if(timed.event() instanceof MatchRoundEvent round&&round.roundId()!=null){
            if(round.signal()==MatchSignal.ROUND_START||round.signal()==MatchSignal.MATCH_START){if(!openRounds.containsKey(round.roundId())){require(openRounds.size()<128,"Active round index cap");openRounds.put(round.roundId(),timed.stamp().timeUs());}}
            if(round.signal()==MatchSignal.ROUND_END){Long began=openRounds.remove(round.roundId());if(began!=null)spool(2,round.roundId(),began,timed.stamp().timeUs(),0);}
        }
    }
    private void spool(int type,long a,long b,long c,long d)throws IOException{
        if(spoolRecords>=(limits.indexBytes()-8)/40)throw new EprjException("MEMORY_LIMIT","Bounded sidecar index policy reached");
        ByteBuffer record=ByteBuffer.allocate(40).order(ByteOrder.LITTLE_ENDIAN);record.putLong(type).putLong(a).putLong(b).putLong(c).putLong(d).flip();writeAll(indexSpool,record,indexPart);spoolRecords++;
    }
    public CommitResult commit(Reason completionReason)throws IOException{
        ensureWriting();try{
            if(currentEpoch!=null)spool(3,currentEpoch.epochId(),currentEpoch.startUs(),-1,0);
            for(var round:openRounds.entrySet())spool(2,round.getKey(),round.getValue(),-1,0);
            openRounds.clear();currentEpoch=null;
            indexSpool.position(8);long remaining=spoolRecords;
            while(remaining>0){int count=(int)Math.min(8192,remaining);List<CheckpointIndex> checkpoints=new ArrayList<>();List<RoundRange> rounds=new ArrayList<>();List<EpochRange> epochs=new ArrayList<>();
                ByteBuffer data=ByteBuffer.allocate(count*40).order(ByteOrder.LITTLE_ENDIAN);readAll(indexSpool,data);data.flip();
                for(int i=0;i<count;i++){long type=data.getLong(),a=data.getLong(),b=data.getLong(),c=data.getLong(),d=data.getLong();if(type==1)checkpoints.add(new CheckpointIndex(a,b,c,d));else if(type==2)rounds.add(new RoundRange(a,b,c<0?null:c));else if(type==3)epochs.add(new EpochRange(a,b,c<0?null:c));else throw new EprjException("INDEX","Corrupt owned sidecar index");}
                appendInternal(new Frame(frames,lastTime,FrameType.FINAL_INDEX,true,new FinalIndex(checkpoints,rounds,epochs)),true);remaining-=count;
            }
            if(spoolRecords==0)appendInternal(new Frame(frames,lastTime,FrameType.FINAL_INDEX,true,new FinalIndex(List.of(),List.of(),List.of())),true);
            Bytes prefix=new Bytes(digest.digest());Footer provisional=new Footer(frames,lastEvent,frames+1,events,64,completionReason,prefix);
            int footerLength=EprjWire.encodeFrame(new Frame(frames,lastTime,FrameType.FOOTER,true,provisional),false).length;
            Footer footer=new Footer(frames,lastEvent,frames+1,events,Math.addExact(written,footerLength),completionReason,prefix);
            appendInternal(new Frame(frames,lastTime,FrameType.FOOTER,true,footer),false);
            faults.before(Operation.FORCE,part);journal.force(true);faults.before(Operation.FORCE,indexPart);indexSpool.force(true);
            faults.before(Operation.CLOSE,part);journal.close();journal=null;faults.before(Operation.CLOSE,indexPart);indexSpool.close();indexSpool=null;
            // Non-replacing same-filesystem move plus READY manifest: existing files are never overwritten.
            faults.before(Operation.RENAME,part);EprjPaths.absent(target);io.moveClosed(part,target);
            faults.before(Operation.RENAME,indexPart);EprjPaths.absent(index);io.moveClosed(indexPart,index);
            faults.before(Operation.MANIFEST,manifest);publishManifest(completionReason);
            status=Status.READY;closed=true;validator.close();scratch.close();return new CommitResult(status,target,manifest,index,written,frames,events);
        }catch(IOException|RuntimeException ex){fail(ex);releaseChannels(ex);closed=true;validator.close();scratch.close();throw ex;}
    }
    private void publishManifest(Reason reason)throws IOException{
        String text="{\n  \"schemaVersion\":1,\n  \"recordingId\":\""+header.recordingId()+"\",\n  \"status\":\"READY\",\n  \"journal\":\""+target.getFileName()+"\",\n  \"index\":\""+index.getFileName()+"\",\n  \"bytes\":"+written+",\n  \"frames\":"+frames+",\n  \"events\":"+events+",\n  \"completionReason\":\""+reason.name()+"\",\n  \"commitMethod\":\"NON_REPLACING_SAME_FILESYSTEM_MOVE_AND_MANIFEST\",\n  \"directoryFsyncGuaranteed\":false\n}\n";
        Path staging=manifest.resolveSibling(manifest.getFileName()+".staging-"+UUID.randomUUID());
        try(EprjJournalIo.Channel file=io.openNew(staging,false)){writeAll(file,ByteBuffer.wrap(text.getBytes(StandardCharsets.UTF_8)),staging);faults.before(Operation.FORCE,staging);file.force(true);}
        faults.before(Operation.RENAME,staging);EprjPaths.absent(manifest);io.moveClosed(staging,manifest);
    }
    private void writeJournal(byte[] bytes,boolean updateDigest)throws IOException{if(bytes.length>limits.maxFileBytes()-written)throw new EprjException("FILE_LIMIT","Journal quota reached");writeAll(journal,ByteBuffer.wrap(bytes),part);written+=bytes.length;if(updateDigest)digest.update(bytes);}
    private void writeAll(EprjJournalIo.Channel channel,ByteBuffer data,Path path)throws IOException{faults.before(Operation.WRITE,path);int stalls=0;while(data.hasRemaining()){int n=channel.write(data);if(n==0){if(++stalls>16)throw new IOException("FileChannel write made no progress");}else stalls=0;}}
    private static void readAll(EprjJournalIo.Channel channel,ByteBuffer data)throws IOException{int stalls=0;while(data.hasRemaining()){int n=channel.read(data);if(n<0)throw new IOException("Truncated owned index spool");if(n==0){if(++stalls>16)throw new IOException("FileChannel read made no progress");}else stalls=0;}}
    private void ensureWriting()throws IOException{if(closed||status!=Status.WRITING)throw new IOException("Writer is not WRITING: "+status);}
    private void fail(Throwable error){status=error instanceof EprjException ex&&ex.code().equals("FILE_LIMIT")?Status.QUOTA_REACHED:Status.IO_FAILED;}
    private void releaseChannels(Throwable failure){for(EprjJournalIo.Channel channel:new EprjJournalIo.Channel[]{journal,indexSpool})if(channel!=null)try{channel.close();}catch(IOException ex){failure.addSuppressed(ex);}journal=indexSpool=null;}
    @Override public void close()throws IOException{if(closed)return;closed=true;IOException failure=null;try{if(journal!=null)journal.close();}catch(IOException ex){failure=ex;}try{if(indexSpool!=null)indexSpool.close();}catch(IOException ex){if(failure==null)failure=ex;else failure.addSuppressed(ex);}finally{validator.close();scratch.close();journal=indexSpool=null;if(status==Status.WRITING)status=Status.CLOSED;}if(failure!=null){status=Status.IO_FAILED;throw failure;}}
}
