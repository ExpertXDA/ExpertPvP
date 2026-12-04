package dev.expertpvp.replay.storage.transport;

import dev.expertpvp.modules.MatchManifest;
import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.storage.*;
import java.nio.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.*;
import static dev.expertpvp.replay.storage.transport.TransportModel.*;

final class TransportFixture {
    static final UUID SOURCE=UUID.fromString("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"),PLAYER=UUID.fromString("bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb");
    static final String META="{\"gameVersion\":\"1.21.11\",\"modVersion\":\"0.3.0-alpha.1\",\"formatFeatures\":[\"payload-schema-1\"],\"dictionaryVersion\":1,\"capturePolicy\":\"CLIENT_OBSERVED_BOUNDED\",\"privacyFlags\":{\"recordChat\":false,\"recordTokens\":false,\"recordHiddenInventories\":false,\"uploadTelemetry\":false},\"host\":\"private.example\",\"serverProfileId\":\"private.profile\"}";
    static Path journal(Path directory,UUID recording)throws Exception{return journal(directory,recording,false,null,774);}
    static Path journal(Path directory,UUID recording,boolean customStrings,VisualAttachment visual,int protocol)throws Exception{
        var equipment=customStrings?new EquipmentDescriptor("minecraft:stick",1,null,null,null,null,false,null,new CustomModel(List.of(),List.of(),List.of("private-model-text"),List.of())):null;return journal(directory,recording,META,equipment,visual,protocol,false);
    }
    static Path journal(Path directory,UUID recording,String meta,EquipmentDescriptor equipment,boolean privateContent)throws Exception{return journal(directory,recording,meta,equipment,null,774,privateContent);}
    private static Path journal(Path directory,UUID recording,String meta,EquipmentDescriptor equipment,VisualAttachment visual,int protocol,boolean privateContent)throws Exception{
        Files.createDirectories(directory);Path path=directory.resolve(recording+".eprj");long f=0;var epoch=new EpochBegin(1,"minecraft:overworld",0,0,0,Reason.MANUAL,null);var boundary=new MatchRoundEvent(MatchSignal.MATCH_START,SOURCE,null,1L,privateContent?"hidden":"private.profile",1,privateContent?"hidden":"private.rule",SignalSource.SYSTEM,.8f,List.of(new Participant(PLAYER,null,privateContent?null:"PrivatePlayer")),Outcome.UNKNOWN,Reason.MATCH_START);var visuals=new ArrayList<VisualEvent>();long lastEvent=3;
        try(var writer=new EprjJournalWriter(path,new Header(recording,1234,protocol,1),EprjLimits.DEFAULT)){
            writer.append(new Frame(f++,0,FrameType.META,true,new Meta(meta)));
            if(equipment!=null)writer.append(new Frame(f++,0,FrameType.EQUIPMENT_DICTIONARY,true,new EquipmentDictionary(List.of(new EquipmentDefinition(1,equipment)))));
            writer.append(batch(f++,0,FrameType.EPOCH_BEGIN,new TimedEvent(new Stamp(0,1,0),epoch)));
            writer.append(batch(f++,10,FrameType.MATCH_ROUND_EVENTS,new TimedEvent(new Stamp(10,2,1),boundary)));
            writer.append(batch(f++,20,FrameType.USER_MARKERS,new TimedEvent(new Stamp(20,3,2),new UserMarker(false,1,10,2L,null,privateContent?null:"private-marker-text"))));
            if(visual!=null){var event=new VisualEvent(VisualScope.EPOCH,null,null,1L,visual);visuals.add(event);writer.append(batch(f++,25,FrameType.VISUAL_EVENTS,new TimedEvent(new Stamp(25,4,2),event)));lastEvent=4;}
            writer.append(new Frame(f++,30,FrameType.CHECKPOINT,true,new Checkpoint(new Stamp(30,lastEvent,2),epoch,null,List.of(),List.of(),List.of(boundary),visuals,List.of())));writer.commit(Reason.MANUAL);
        }return path;
    }
    private static Frame batch(long frame,long base,FrameType type,TimedEvent event){return new Frame(frame,base,type,EprjWire.requires(type),new EventBatch(type,List.of(event)));}
    static Grouping grouping(UUID recording){return new Grouping(new MatchManifest(SOURCE,1,"RECORDED",List.of(),List.of(new MatchManifest.SegmentRef(recording,SOURCE,recording+".eprj",0,30,1,3,false,"MANUAL")),false,"raw source reason"),Privacy.ORIGINAL);}
    static BundleSource bundle(Path journal,UUID recording){return new BundleSource(grouping(recording),List.of(new JournalSource(journal,JournalMode.COMPLETE)),List.of());}
    static byte[] rawOptional(long sequence,long base){byte[] bytes=new byte[35];var b=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);b.putInt(3).putInt(3).putShort((short)60000).put((byte)0).put((byte)0).putLong(sequence).putLong(base).putInt(0).put(new byte[]{7,8,9});crc(bytes);return bytes;}
    static void crc(byte[] frame){var crc=new CRC32C();crc.update(frame,0,28);crc.update(frame,32,frame.length-32);ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN).putInt(28,(int)crc.getValue());}
    static Path withUnknownOptional(Path original,Path destination)throws Exception{
        byte[] source=Files.readAllBytes(original);List<EprjCompactIndex.FrameMeta> metadata;Frame footer;
        try(var reader=new EprjJournalReader(original,EprjLimits.DEFAULT)){metadata=List.copyOf(reader.frames());footer=reader.readFrame(reader.frameCount()-1);}
        int insert=(int)metadata.stream().filter(m->m.rawType()==50).findFirst().orElseThrow().offset();int footerAt=(int)metadata.get(metadata.size()-1).offset();byte[] unknown=rawOptional(metadata.size()-2,30);var prefix=new java.io.ByteArrayOutputStream();prefix.write(source,0,insert);prefix.write(unknown);
        for(var meta:metadata)if(meta.offset()>=insert&&meta.offset()<footerAt){byte[] frame=Arrays.copyOfRange(source,(int)meta.offset(),(int)meta.offset()+meta.encodedLength());var b=ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN);b.putLong(12,b.getLong(12)+1);crc(frame);prefix.write(frame);}
        var old=(Footer)footer.payload();long sequence=footer.sequence()+1;var hash=new Bytes(MessageDigest.getInstance("SHA-256").digest(prefix.toByteArray()));var temporary=new Footer(sequence,old.lastEventSeq(),old.totalFrames()+1,old.totalEvents(),64,old.completionReason(),hash);int length=EprjWire.encodeFrame(new Frame(sequence,30,FrameType.FOOTER,true,temporary),false).length;var finalFooter=new Footer(sequence,old.lastEventSeq(),old.totalFrames()+1,old.totalEvents(),prefix.size()+length,old.completionReason(),hash);prefix.write(EprjWire.encodeFrame(new Frame(sequence,30,FrameType.FOOTER,true,finalFooter),false));Files.write(destination,prefix.toByteArray());return destination;
    }
    static byte[] summary(){return ("{\"schema\":1,\"summary\":[\""+SOURCE+"\",\""+PLAYER+"\",[0,1,0],[20,3,2],\"WIN\",\"OBSERVED\",\"expertpvp.metrics/1\",false,{},[],[],[\""+SOURCE+"\",\""+PLAYER+"\",[0,1,0],[[\"expertpvp.metrics/1\",0.9,3000000,2000000,50,150,2],64,true,[]],[],[20,3,2],\"WIN\",\"OBSERVED\",null]]}").getBytes(java.nio.charset.StandardCharsets.UTF_8);}
    static Path compressedFooter(Path original,Path target)throws Exception{
        byte[] all=Files.readAllBytes(original);Frame frame;int offset;try(var reader=new EprjJournalReader(original,EprjLimits.DEFAULT)){frame=reader.readFrame(reader.frameCount()-1);offset=(int)reader.frames().get(reader.frameCount()-1).offset();}var old=(Footer)frame.payload();byte[] first=EprjWire.encodePayload(FrameType.FOOTER,new Footer(old.lastFrameSeq(),old.lastEventSeq(),old.totalFrames(),old.totalEvents(),64,old.completionReason(),old.prefixSha256()));
        int storedBytes=first.length+11;byte[] payload=EprjWire.encodePayload(FrameType.FOOTER,new Footer(old.lastFrameSeq(),old.lastEventSeq(),old.totalFrames(),old.totalEvents(),offset+32+storedBytes,old.completionReason(),old.prefixSha256()));var deflater=new Deflater(Deflater.NO_COMPRESSION);byte[] zipped=new byte[512];deflater.setInput(payload);deflater.finish();int n=deflater.deflate(zipped);deflater.end();if(n!=storedBytes)throw new IllegalStateException("Unexpected zlib level0 footer size");byte[] footer=new byte[32+n];var b=ByteBuffer.wrap(footer).order(ByteOrder.LITTLE_ENDIAN);b.putInt(n).putInt(payload.length).putShort((short)51).put((byte)1).put((byte)1).putLong(frame.sequence()).putLong(frame.baseTimeUs()).putInt(0).put(zipped,0,n);crc(footer);var out=new java.io.ByteArrayOutputStream();out.write(all,0,offset);out.write(footer);Files.write(target,out.toByteArray());return target;
    }
    static void resignBundle(byte[] bytes)throws Exception{byte[] hash=MessageDigest.getInstance("SHA-256").digest(Arrays.copyOf(bytes,bytes.length-40));System.arraycopy(hash,0,bytes,bytes.length-40,32);}
}
