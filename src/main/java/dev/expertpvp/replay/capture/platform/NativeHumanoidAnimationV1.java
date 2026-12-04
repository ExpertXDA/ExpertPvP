package dev.expertpvp.replay.capture.platform;

import dev.expertpvp.replay.model.EprjModel.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Optional own adapter; does not reinterpret the frozen normalized WALK channel. */
public final class NativeHumanoidAnimationV1 {
    public static final String KEY="expertpvp:native_humanoid_animation";
    public static final int VERSION=1,BYTES=25;
    public record Sample(long timeUs,long clientTickSeq,float rawWalkPosition,float walkSpeed){
        public Sample{
            if(timeUs<0||clientTickSeq<0||!Float.isFinite(rawWalkPosition)||Math.abs(rawWalkPosition)>10_000_000||!Float.isFinite(walkSpeed)||walkSpeed<0||walkSpeed>16)
                throw new IllegalArgumentException("Invalid native humanoid sample");
        }
    }
    private NativeHumanoidAnimationV1(){}
    public static VisualAttachment encode(long timeUs,long clientTickSeq,float rawWalkPosition,float walkSpeed){
        Sample sample=new Sample(timeUs,clientTickSeq,rawWalkPosition,walkSpeed);
        ByteBuffer output=ByteBuffer.allocate(BYTES).order(ByteOrder.LITTLE_ENDIAN);
        output.put((byte)1).putLong(sample.timeUs()).putLong(sample.clientTickSeq()).putFloat(sample.rawWalkPosition()).putFloat(sample.walkSpeed());
        return new VisualAttachment(KEY,VERSION,new OpaqueVisual(new Bytes(output.array())));
    }
    public static Sample decode(VisualAttachment attachment){
        if(!KEY.equals(attachment.adapterKey())||attachment.adapterVersion()!=VERSION||!(attachment.data() instanceof OpaqueVisual opaque)||opaque.bytes().size()!=BYTES)
            throw new IllegalArgumentException("Not a native humanoid v1 attachment");
        ByteBuffer input=ByteBuffer.wrap(opaque.bytes().array()).order(ByteOrder.LITTLE_ENDIAN);
        if(input.get()!=1)throw new IllegalArgumentException("Native humanoid schema");
        return new Sample(input.getLong(),input.getLong(),input.getFloat(),input.getFloat());
    }
}
