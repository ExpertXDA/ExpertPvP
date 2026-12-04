package dev.expertpvp.replay.capture;

import dev.expertpvp.replay.model.EprjModel.*;

/** Estimates the memory needed for capture queue entries. */
final class CaptureCost {
    private CaptureCost(){}
    static long string(String value){if(value==null)return 0;return 64+value.length()*4L;}
    static long aux(CaptureAux aux){
        long bytes=256+aux.blockLight().size()*2L+aux.skyLight().size()*2L;
        if(aux.biome()!=null){bytes+=256+aux.biome().packed().size()*2L;for(String key:aux.biome().palette())bytes+=string(key);}
        for(VisualAttachment a:aux.attachments())bytes+=visual(a);return bytes;
    }
    static long visual(VisualAttachment a){
        VisualData data=a.data();if(!(data instanceof ProjectileVisual||data instanceof TntVisual||data instanceof CrystalVisual||data instanceof ItemVisual||data instanceof OpaqueVisual))throw new IllegalArgumentException("Visual data must be a closed immutable DTO");
        return 512+string(a.adapterKey())+(data instanceof OpaqueVisual o?o.bytes().size()*2L:256);
    }
    static long equipment(EquipmentDescriptor d){
        long bytes=512+string(d.itemKey())+string(d.itemModel());if(d.trim()!=null)bytes+=string(d.trim().materialKey())+string(d.trim().patternKey());
        if(d.customModel()!=null){CustomModel c=d.customModel();bytes+=(c.floats().size()+c.flags().size()+c.colors().size())*32L;for(String s:c.strings())bytes+=string(s);}return bytes;
    }
    static long event(Event e){
        if(e instanceof VisualEvent v)return 512+visual(v.attachment());
        if(e instanceof MatchRoundEvent m){long n=1024+string(m.profileId())+string(m.ruleId());for(Participant p:m.participants())n+=128+string(p.displayName());return n;}
        if(e instanceof UserMarker m)return 256+string(m.note());return 1024;
    }
}
