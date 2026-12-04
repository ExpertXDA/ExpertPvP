package dev.expertpvp.replay.storage.transport;

import com.google.gson.*;
import dev.expertpvp.replay.capture.CaptureBoundsV1;
import dev.expertpvp.replay.capture.platform.HumanoidVisualV1;
import dev.expertpvp.replay.capture.platform.NativeHumanoidAnimationV1;
import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.storage.*;
import java.io.*;
import java.nio.*;
import java.util.*;
import static dev.expertpvp.replay.storage.transport.TransportModel.*;
import static dev.expertpvp.replay.storage.transport.TransportIo.*;

/** Typed derivative only. Unsupported private channels fail before any destination leaf is requested. */
final class PrivacyRewriter {
    private PrivacyRewriter(){}
    static void preflight(JournalOps.Source source,TransportLimits limits,ByteBudget budget,Cancellation cancel)throws IOException{
        preflight(source,limits,budget,EprjDecodeBudget.forOperation(limits.maxOperationBytes()),cancel);
    }
    static void preflight(JournalOps.Source source,TransportLimits limits,ByteBudget budget,EprjDecodeBudget decodeBudget,Cancellation cancel)throws IOException{
        EprjJournalReader.FrameVisitor visitor=(ordinal,location,frame)->transform(frame);
        try(var reader=JournalOps.reader(source,limits,budget,decodeBudget,visitor,cancel)){require(reader.frameCount()>0,"PRIVACY_UNSUPPORTED","A prefix without complete META cannot declare private export");}
    }
    static void verifyPrivate(JournalOps.Source source,TransportLimits limits,ByteBudget budget,Cancellation cancel)throws IOException{
        verifyPrivate(source,limits,budget,EprjDecodeBudget.forOperation(limits.maxOperationBytes()),cancel);
    }
    static void verifyPrivate(JournalOps.Source source,TransportLimits limits,ByteBudget budget,EprjDecodeBudget decodeBudget,Cancellation cancel)throws IOException{
        EprjJournalReader.FrameVisitor visitor=(ordinal,location,frame)->verifyPrivateFrame(frame);
        try(var reader=JournalOps.reader(source,limits,budget,decodeBudget,visitor,cancel)){require(reader.frameCount()>0,"PRIVACY_CLAIM","Private prefix has no META");}
    }
    private static void verifyPrivateFrame(Frame frame)throws IOException{
        transform(frame);
        if(frame.payload() instanceof Meta meta){var root=JsonParser.parseString(meta.json()).getAsJsonObject();require(!root.has("host")&&!root.has("serverProfileId")&&!root.has("resourcePackHashes")&&root.getAsJsonObject("privacyFlags").has("anonymized")&&root.getAsJsonObject("privacyFlags").get("anonymized").getAsBoolean(),"PRIVACY_CLAIM","Journal does not match its private export declaration");}
        if(frame.payload() instanceof EquipmentDictionary dictionary)require(dictionary.equals(privateEquipment(dictionary)),"PRIVACY_CLAIM","Private export contains equipment resource selectors");
        if(frame.payload() instanceof EventBatch batch)for(var timed:batch.events()){if(timed.event() instanceof MatchRoundEvent b)privateBoundary(b);if(timed.event() instanceof UserMarker m)require(m.note()==null,"PRIVACY_CLAIM","Private export contains marker text");}
        if(frame.payload() instanceof Checkpoint cp)for(var b:cp.activeBoundaries())privateBoundary(b);
        if(frame.payload() instanceof EventBatch batch)for(var timed:batch.events())if(timed.event() instanceof VisualEvent v)privateVisual(v.attachment());
        if(frame.payload() instanceof Checkpoint cp)for(var v:cp.activeVisuals())privateVisual(v.attachment());
        if(frame.payload() instanceof SectionPages pages)for(var p:pages.pages())for(var a:p.attachments())privateVisual(a);
    }
    private static void privateBoundary(MatchRoundEvent boundary)throws IOException{require(boundary.profileId().equals("hidden")&&boundary.ruleId().equals("hidden")&&boundary.participants().stream().allMatch(p->p.displayName()==null),"PRIVACY_CLAIM","Private export contains participant/profile labels");}
    private static void privateVisual(VisualAttachment attachment)throws IOException{require(attachment.equals(visual(attachment)),"PRIVACY_CLAIM","Private visual payload is not its canonical redacted form");}
    private static VisualAttachment visual(VisualAttachment attachment)throws IOException{
        if(!(attachment.data() instanceof OpaqueVisual))return attachment;
        if(CombatObservationPrivacy.KEY.equals(attachment.adapterKey()))return CombatObservationPrivacy.redact(attachment);
        try{switch(attachment.adapterKey()){
            case CaptureBoundsV1.KEY->CaptureBoundsV1.decode(attachment);
            case NativeHumanoidAnimationV1.KEY->NativeHumanoidAnimationV1.decode(attachment);
            case HumanoidVisualV1.KEY->HumanoidVisualV1.decode(attachment);
            default->throw new EprjException("PRIVACY_UNSUPPORTED","Unknown opaque visual channel");
        }return attachment;}catch(IllegalArgumentException failure){throw new EprjException("PRIVACY_UNSUPPORTED","Malformed numeric visual channel",failure);}
    }
    private static MatchRoundEvent boundary(MatchRoundEvent value){return new MatchRoundEvent(value.signal(),value.matchId(),value.roundId(),value.epochId(),"hidden",value.profileVersion(),"hidden",value.source(),value.confidence(),value.participants().stream().map(p->new Participant(p.uuid(),p.track(),null)).toList(),value.outcome(),value.reason());}
    private static EquipmentDescriptor privateEquipment(EquipmentDescriptor value){return new EquipmentDescriptor(value.itemKey(),value.count(),value.damage(),value.maxDamage(),value.dyeRgb(),null,value.glint(),null,null);}
    private static EquipmentDictionary privateEquipment(EquipmentDictionary value)throws IOException{
        var entries=new ArrayList<EquipmentDefinition>();for(var entry:value.entries()){var descriptor=entry.descriptor();require(descriptor.customModel()==null||descriptor.customModel().strings().isEmpty(),"PRIVACY_UNSUPPORTED","Custom-model strings cannot be privately exported");entries.add(new EquipmentDefinition(entry.id(),privateEquipment(descriptor)));}return new EquipmentDictionary(entries);
    }
    private static Event event(Event value)throws IOException{
        if(value instanceof MatchRoundEvent b)return boundary(b);if(value instanceof UserMarker m)return new UserMarker(m.remove(),m.markerId(),m.targetTimeUs(),m.targetEventSeq(),m.rangeEndUs(),null);if(value instanceof VisualEvent v)return new VisualEvent(v.scope(),v.track(),v.section(),v.epochId(),visual(v.attachment()));return value;
    }
    private static Frame transform(Frame frame)throws IOException{
        require(frame.type()!=null&&!(frame.payload() instanceof UnknownPayload),"PRIVACY_UNSUPPORTED","Unknown optional frame cannot be privately exported");Payload payload=frame.payload();
        if(payload instanceof Meta meta){var root=JsonParser.parseString(meta.json()).getAsJsonObject();root.remove("host");root.remove("serverProfileId");root.remove("resourcePackHashes");root.getAsJsonObject("privacyFlags").addProperty("anonymized",true);payload=new Meta(root.toString());}
        else if(payload instanceof EquipmentDictionary dictionary)payload=privateEquipment(dictionary);
        else if(payload instanceof SectionPages pages){var changed=new ArrayList<SectionPage>();for(var page:pages.pages()){var attachments=new ArrayList<VisualAttachment>();for(var attachment:page.attachments())attachments.add(visual(attachment));changed.add(EprjWire.pageWithDigest(new SectionPage(page.pageId(),page.palette(),page.bits(),page.packed(),page.knownMode(),page.knownMask(),page.blockLight(),page.skyLight(),page.biome(),attachments,page.digest())));}payload=new SectionPages(changed);}
        else if(payload instanceof EventBatch batch){var events=new ArrayList<TimedEvent>();for(var timed:batch.events())events.add(new TimedEvent(timed.stamp(),event(timed.event())));payload=new EventBatch(batch.type(),events);}
        else if(payload instanceof Checkpoint cp){var visuals=new ArrayList<VisualEvent>();for(var v:cp.activeVisuals())visuals.add((VisualEvent)event(v));payload=new Checkpoint(cp.stamp(),cp.currentEpoch(),cp.roundId(),cp.sections(),cp.entities(),cp.activeBoundaries().stream().map(PrivacyRewriter::boundary).toList(),visuals,cp.gaps());}
        return new Frame(frame.sequence(),frame.baseTimeUs(),frame.type(),frame.required(),payload);
    }
    static JournalInfo rewrite(JournalOps.Source source,JournalOps.Verified verified,OutputTarget output,TransportLimits limits,ByteBudget budget,byte[] scratch,Cancellation cancel)throws IOException{
        return rewrite(source,verified,output,limits,budget,EprjDecodeBudget.forOperation(limits.maxOperationBytes()),scratch,cancel);
    }
    static JournalInfo rewrite(JournalOps.Source source,JournalOps.Verified verified,OutputTarget output,TransportLimits limits,ByteBudget budget,EprjDecodeBudget decodeBudget,byte[] scratch,Cancellation cancel)throws IOException{
        try(var reader=JournalOps.reader(source,limits,budget,decodeBudget,EprjJournalReader.FrameVisitor.NONE,cancel);var encoder=budget.reserve(4L*1024*1024);var offsetsMemory=budget.reserve(reader.checkpointLocators().size()*8L+64)){
            long[] offsets=new long[reader.checkpointLocators().size()];int copiedCheckpoints=0,indexCheckpoint=0;long written=64;var digest=digest();byte[] header=EprjWire.encodeHeader(verified.header());write(output.channel(),ByteBuffer.wrap(header),cancel);digest.update(header);
            for(int i=0;i<reader.frameCount();i++){cancel.check();try(var lease=reader.leaseFrame(i)){Frame original=lease.frame(),frame=transform(original);
                if(frame.payload() instanceof Checkpoint)offsets[copiedCheckpoints++]=written;
                if(frame.payload() instanceof FinalIndex index){var mapped=new ArrayList<CheckpointIndex>();for(var cp:index.checkpoints()){require(indexCheckpoint<copiedCheckpoints,"PRIVACY_INDEX","Index precedes copied checkpoint");mapped.add(new CheckpointIndex(cp.timeUs(),cp.eventSeq(),offsets[indexCheckpoint++],cp.epochId()));}frame=new Frame(frame.sequence(),frame.baseTimeUs(),frame.type(),frame.required(),new FinalIndex(mapped,index.rounds(),index.epochs()));}
                byte[] bytes;
                if(frame.payload() instanceof Footer old){var prefix=new Bytes(digest.digest());var provisional=new Footer(old.lastFrameSeq(),old.lastEventSeq(),old.totalFrames(),old.totalEvents(),64,old.completionReason(),prefix);int length=EprjWire.encodeFrame(new Frame(frame.sequence(),frame.baseTimeUs(),FrameType.FOOTER,true,provisional),false).length;var footer=new Footer(old.lastFrameSeq(),old.lastEventSeq(),old.totalFrames(),old.totalEvents(),add(written,length),old.completionReason(),prefix);bytes=EprjWire.encodeFrame(new Frame(frame.sequence(),frame.baseTimeUs(),FrameType.FOOTER,true,footer),false);}
                else{bytes=EprjWire.encodeFrame(frame,true);digest.update(bytes);}
                require(bytes.length<=limits.journalLimits().maxFileBytes()-written,"TRANSPORT_LIMIT","Private derivative exceeds journal admission");write(output.channel(),ByteBuffer.wrap(bytes),cancel);written+=bytes.length;
            }}
            output.force().run();Bytes hash=hash(output.path(),limits.journalLimits().maxFileBytes(),scratch,cancel);var proof=source.mode()==JournalMode.RECOVERED_PREFIX?new PrefixIdentity(verified.header().recordingId(),written,hash):null;return JournalOps.inspect(new JournalOps.Source(output.path(),0,written,source.mode(),proof),limits,budget,decodeBudget,scratch,cancel).info();
        }
    }
}
