package dev.expertpvp.replay.capture;

import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.playback.SceneSnapshot;
import java.nio.*;
import java.util.*;

/** Encodes the recorded region as an optional epoch attachment. */
public final class CaptureBoundsV1 {
    public static final String KEY="expertpvp:capture_bounds";
    private CaptureBoundsV1(){}
    public record Bounds(int centerX,int centerY,int centerZ,int spansX,int spansY,int spansZ){
        public Bounds{if(spansX!=6||spansY!=4||spansZ!=6)throw new IllegalArgumentException("Capture bounds v1 spans must be 6,4,6");}
        public boolean contains(SectionPos position){return inside(position.x(),centerX,spansX)&&inside(position.y(),centerY,spansY)&&inside(position.z(),centerZ,spansZ);}
        private static boolean inside(int value,int center,int span){long lower=(long)center-span/2;return value>=lower&&(long)value<lower+span;}
    }
    public static VisualAttachment encode(int centerX,int centerY,int centerZ){
        ByteBuffer bytes=ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN);bytes.put((byte)1).putInt(centerX).putInt(centerY).putInt(centerZ).put((byte)6).put((byte)4).put((byte)6);
        return new VisualAttachment(KEY,1,new OpaqueVisual(new Bytes(bytes.array())));
    }
    public static Bounds decode(VisualAttachment attachment){
        if(attachment==null||!KEY.equals(attachment.adapterKey())||attachment.adapterVersion()!=1||!(attachment.data() instanceof OpaqueVisual opaque)||opaque.bytes().size()!=16)
            throw new IllegalArgumentException("Invalid capture bounds adapter/version/length");
        ByteBuffer data=ByteBuffer.wrap(opaque.bytes().array()).order(ByteOrder.LITTLE_ENDIAN);
        if((data.get()&255)!=1)throw new IllegalArgumentException("Unknown capture bounds schema");
        return new Bounds(data.getInt(),data.getInt(),data.getInt(),data.get()&255,data.get()&255,data.get()&255);
    }
    /** Malformed/unknown optional metadata cannot grant a geometric coverage claim. */
    public static Optional<Bounds> find(SceneSnapshot snapshot){
        if(snapshot.epoch()==null)return Optional.empty();Bounds found=null;
        for(VisualEvent visual:snapshot.visuals())if(visual.scope()==VisualScope.EPOCH&&Objects.equals(visual.epochId(),snapshot.epoch().epochId())&&KEY.equals(visual.attachment().adapterKey())){
            try{found=decode(visual.attachment());}catch(IllegalArgumentException invalid){return Optional.empty();}
        }
        return Optional.ofNullable(found);
    }
}
