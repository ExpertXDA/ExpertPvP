package dev.expertpvp.replay.capture;

import dev.expertpvp.replay.model.EprjModel.*;
import java.util.List;

/** Copied optional visual channels; absence is explicit and never converted into fabricated light/biome. */
public record CaptureAux(Bytes blockLight,Bytes skyLight,BiomeData biome,List<VisualAttachment> attachments,long fidelityMask){
    public static final CaptureAux UNKNOWN=new CaptureAux(Bytes.EMPTY,Bytes.EMPTY,null,List.of(),
        Fidelity.MISSING_BLOCK_LIGHT.bit()|Fidelity.MISSING_SKY_LIGHT.bit()|Fidelity.MISSING_BIOME.bit());
    public CaptureAux{attachments=List.copyOf(attachments);}
}
