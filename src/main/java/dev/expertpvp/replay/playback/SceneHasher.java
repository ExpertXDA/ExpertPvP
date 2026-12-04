package dev.expertpvp.replay.playback;

import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.storage.EprjWire;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

/** Canonical logical-state hash. Page ids, palette layout, COW history and resident object identity are excluded. */
final class SceneHasher {
    private SceneHasher(){}
    static String hash(SceneSnapshot scene){
        try{
            MessageDigest digest=MessageDigest.getInstance("SHA-256");
            text(digest,"ExpertReplay.logical-scene.v1");
            if(scene.epoch()==null){number(digest,scene.stamp().timeUs());number(digest,scene.stamp().eventSeq());return HexFormat.of().formatHex(digest.digest());}
            List<EntityState> entities=scene.entities().entrySet().stream().sorted(Map.Entry.comparingByKey(SceneSnapshot.TRACK_ORDER)).map(Map.Entry::getValue).toList();
            Checkpoint normalized=new Checkpoint(scene.stamp(),scene.epoch(),scene.roundId(),List.of(),entities,scene.boundaries(),scene.visuals(),scene.gaps());
            bytes(digest,EprjWire.encodePayload(FrameType.CHECKPOINT,normalized));
            number(digest,scene.sections().size());
            for(var entry:scene.sections().entrySet().stream().sorted(Map.Entry.comparingByKey(SceneSnapshot.SECTION_ORDER)).toList()){
                var p=entry.getKey();var section=entry.getValue();var assignment=section.assignment();var source=section.sourcePage();
                number(digest,p.x());number(digest,p.y());number(digest,p.z());number(digest,assignment.epochId());number(digest,assignment.incarnationId());
                number(digest,assignment.coverageStart());number(digest,assignment.coverageEnd()==null?-1:assignment.coverageEnd());
                number(digest,assignment.coverage().id());number(digest,assignment.reason().id());number(digest,assignment.fidelityMask());
                section.cells().updateDigest(digest);bytes(digest,source.blockLight().array());bytes(digest,source.skyLight().array());
                if(source.biome()==null)number(digest,0);
                else{
                    number(digest,1);BiomeData biome=source.biome();byte[] packed=biome.packed().array();
                    // Normalize biome palette ordering as well as block palette ordering.
                    for(int i=0;i<64;i++){
                        int local=0;
                        if(biome.bits()>0){int bit=i*biome.bits(),offset=bit>>>3,shift=bit&7;int word=packed[offset]&255;
                            if(offset+1<packed.length)word|=(packed[offset+1]&255)<<8;local=(word>>>shift)&((1<<biome.bits())-1);}
                        if(local>=biome.palette().size())throw new IllegalArgumentException("Invalid biome palette index");text(digest,biome.palette().get(local));
                    }
                }
                number(digest,source.attachments().size());
                if(!source.attachments().isEmpty()){
                    var events=new ArrayList<TimedEvent>();long seq=0;
                    for(VisualAttachment attachment:source.attachments())events.add(new TimedEvent(new Stamp(0,seq++,0),
                        new VisualEvent(VisualScope.SECTION,null,new SectionRef(assignment.epochId(),p,assignment.incarnationId()),null,attachment)));
                    bytes(digest,EprjWire.encodePayload(FrameType.VISUAL_EVENTS,new EventBatch(FrameType.VISUAL_EVENTS,events)));
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        }catch(NoSuchAlgorithmException ex){throw new AssertionError(ex);}
        catch(IOException ex){throw new IllegalArgumentException("Scene cannot be encoded canonically",ex);}
    }
    private static void number(MessageDigest digest,long value){digest.update(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(value).array());}
    private static void bytes(MessageDigest digest,byte[] value){number(digest,value.length);digest.update(value);}
    private static void text(MessageDigest digest,String value){bytes(digest,value.getBytes(StandardCharsets.UTF_8));}
}
