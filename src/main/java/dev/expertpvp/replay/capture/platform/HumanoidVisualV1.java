package dev.expertpvp.replay.capture.platform;

import dev.expertpvp.replay.model.EprjModel.*;

/** Approved optional adapter: byte0 schema=1, byte1 flags bit0 LEFT_MAIN_ARM; other bits reserved zero. */
public final class HumanoidVisualV1 {
    public static final String KEY="expertpvp:humanoid";
    private HumanoidVisualV1(){}
    public static VisualAttachment encode(boolean leftHanded){return new VisualAttachment(KEY,1,new OpaqueVisual(new Bytes(new byte[]{1,(byte)(leftHanded?1:0)})));}
    public static boolean decode(VisualAttachment visual){
        if(!KEY.equals(visual.adapterKey())||visual.adapterVersion()!=1||!(visual.data() instanceof OpaqueVisual raw))throw new IllegalArgumentException("Unsupported humanoid visual adapter");
        Bytes data=raw.bytes();
        if(data.size()!=2||data.at(0)!=1||(data.at(1)&~1)!=0)throw new IllegalArgumentException("Invalid humanoid visual v1 flags");
        return (data.at(1)&1)!=0;
    }
}
