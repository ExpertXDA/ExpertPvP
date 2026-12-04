package dev.expertpvp.replay.storage.transport;

import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.storage.*;
import java.io.*;
import java.nio.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.util.*;
import static dev.expertpvp.replay.storage.transport.TransportModel.*;
import static dev.expertpvp.replay.storage.transport.TransportIo.*;

/** P1 semantic checks over an independently opened, bounded read-only journal slice. */
final class JournalOps {
    record Source(Path path,long offset,long bytes,JournalMode mode,PrefixIdentity expected){}
    record Verified(JournalInfo info,Header header,Frame footer,long footerOffset,long firstUs,long lastUs,Long firstSeq,Long lastSeq){}
    private static final class Summary implements EprjJournalReader.FrameVisitor {
        final Set<UUID> sources=new HashSet<>();boolean unknown;Frame footer;long footerOffset,firstUs=Long.MAX_VALUE,lastUs;Long firstSeq,lastSeq;
        Summary(long bytes){footerOffset=bytes;}
        public void visit(int ordinal,EprjCompactIndex.FrameMeta location,Frame frame)throws IOException{
            unknown|=frame.type()==null;lastUs=Math.max(lastUs,frame.baseTimeUs());
            if(frame.payload() instanceof EventBatch batch)for(var event:batch.events()){
                firstUs=Math.min(firstUs,event.stamp().timeUs());lastUs=Math.max(lastUs,event.stamp().timeUs());if(firstSeq==null)firstSeq=event.stamp().eventSeq();lastSeq=event.stamp().eventSeq();
                if(event.event() instanceof MatchRoundEvent boundary)sources.add(boundary.matchId());
            }
            if(frame.payload() instanceof Checkpoint checkpoint){lastUs=Math.max(lastUs,checkpoint.stamp().timeUs());for(var boundary:checkpoint.activeBoundaries())sources.add(boundary.matchId());}
            require(sources.size()<=MAX_SOURCES,"TRANSPORT_SOURCES","Journal source match cap");if(frame.type()==FrameType.FOOTER){footer=frame;footerOffset=location.offset();}
        }
    }
    private JournalOps(){}
    static EprjJournalReader reader(Source source,TransportLimits limits,ByteBudget budget,Cancellation cancel)throws IOException{
        return reader(source,limits,budget,EprjDecodeBudget.forOperation(limits.maxOperationBytes()),EprjJournalReader.FrameVisitor.NONE,cancel);
    }
    static EprjJournalReader reader(Source source,TransportLimits limits,ByteBudget budget,EprjDecodeBudget decodeBudget,EprjJournalReader.FrameVisitor visitor,Cancellation cancel)throws IOException{
        var reader=new EprjJournalReader(source.path(),limits.journalLimits(),budget,path->new SliceFileChannel(read(path,cancel),source.offset(),source.bytes(),cancel),
            EprjJournalReader.CloseObserver.NONE,decodeBudget,cancel::cancelled,visitor);try{cancel.check();return reader;}catch(IOException failure){try{reader.close();}catch(IOException cleanup){failure.addSuppressed(cleanup);}throw failure;}
    }
    static Verified inspect(Source source,TransportLimits limits,ByteBudget budget,byte[] scratch,Cancellation cancel)throws IOException{
        return inspect(source,limits,budget,EprjDecodeBudget.forOperation(limits.maxOperationBytes()),scratch,cancel);
    }
    static Verified inspect(Source source,TransportLimits limits,ByteBudget budget,EprjDecodeBudget decodeBudget,byte[] scratch,Cancellation cancel)throws IOException{
        require(source.bytes()<=limits.journalLimits().maxFileBytes(),"TRANSPORT_LIMIT","Journal exceeds admitted bytes");var before=identity(source.path());Bytes hash=hashRange(source.path(),source.offset(),source.bytes(),scratch,cancel);
        var summary=new Summary(source.bytes());try(var reader=reader(source,limits,budget,decodeBudget,summary,cancel)){
            require(reader.header().protocolId()==774,"TRANSPORT_PROTOCOL","Only Minecraft1.21.11 protocol774 is supported");
            if(source.mode()==JournalMode.COMPLETE)require(reader.status()==EprjJournalReader.Status.READY,"TRANSPORT_NOT_READY","Plain journal import requires a complete verified journal; recover an interrupted prefix explicitly");
            else{var proof=source.expected();require(proof!=null&&proof.recordingId().equals(reader.header().recordingId())&&proof.bytes()==source.bytes()&&proof.sha256().equals(hash),"RECOVERED_IDENTITY","Recovered-prefix identity differs");reader.authorizeRecoveredPrefix(new EprjJournalReader.RecoveredPrefix(proof.recordingId(),proof.bytes(),HexFormat.of().formatHex(proof.sha256().array())),cancel::cancelled);}
            unchanged(source.path(),before);var info=new JournalInfo(reader.header().recordingId(),source.bytes(),hash,source.mode(),reader.frameCount(),reader.eventCount(),summary.sources,summary.unknown);
            return new Verified(info,reader.header(),summary.footer,summary.footerOffset,summary.firstUs==Long.MAX_VALUE?0:summary.firstUs,summary.lastUs,summary.firstSeq,summary.lastSeq);
        }
    }
    static JournalInfo reheader(Source source,Verified verified,OutputTarget output,UUID localId,TransportLimits limits,ByteBudget budget,EprjDecodeBudget decodeBudget,byte[] scratch,Cancellation cancel)throws IOException{
        require(!localId.equals(verified.header().recordingId()),"IMPORT_IDENTITY","Import must allocate a new local recording UUID");var original=verified.header();var header=new Header(localId,original.createdMillis(),original.protocolId(),original.requiredFlags());var prefix=digest();byte[] fixed=EprjWire.encodeHeader(header);prefix.update(fixed);
        long expectedBytes;
        var target=output.channel();try(var input=read(source.path(),cancel)){
            write(target,ByteBuffer.wrap(fixed),cancel);copy(input,source.offset()+64,verified.footerOffset()-64,target,prefix,scratch,cancel);
            if(source.mode()==JournalMode.COMPLETE){var frame=verified.footer();var old=(Footer)frame.payload();var hash=new Bytes(prefix.digest());var provisional=new Footer(old.lastFrameSeq(),old.lastEventSeq(),old.totalFrames(),old.totalEvents(),64,old.completionReason(),hash);int footerLength=EprjWire.encodeFrame(new Frame(frame.sequence(),frame.baseTimeUs(),FrameType.FOOTER,true,provisional),false).length;expectedBytes=add(verified.footerOffset(),footerLength);require(expectedBytes<=limits.journalLimits().maxFileBytes(),"TRANSPORT_LIMIT","Rewritten footer exceeds journal admission");var footer=new Footer(old.lastFrameSeq(),old.lastEventSeq(),old.totalFrames(),old.totalEvents(),expectedBytes,old.completionReason(),hash);write(target,ByteBuffer.wrap(EprjWire.encodeFrame(new Frame(frame.sequence(),frame.baseTimeUs(),FrameType.FOOTER,true,footer),false)),cancel);}
            else expectedBytes=source.bytes();output.force().run();
        }
        Bytes hash=hash(output.path(),limits.journalLimits().maxFileBytes(),scratch,cancel);var expected=source.mode()==JournalMode.RECOVERED_PREFIX?new PrefixIdentity(localId,expectedBytes,hash):null;var checked=inspect(new Source(output.path(),0,expectedBytes,source.mode(),expected),limits,budget,decodeBudget,scratch,cancel);require(checked.info().recordingId().equals(localId),"IMPORT_IDENTITY","Rewritten journal UUID differs");return checked.info();
    }
}
