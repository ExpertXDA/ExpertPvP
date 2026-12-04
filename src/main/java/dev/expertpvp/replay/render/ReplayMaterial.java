package dev.expertpvp.replay.render;

import java.util.Objects;

/** Resource identity only. No texture/model object can arrive through a recording. */
public record ReplayMaterial(String textureKey,Layer layer,Foil foil) {
    public enum Layer { OPAQUE,CUTOUT,TRANSLUCENT,FLUID }
    public enum Foil { NONE, ITEM, ARMOR }
    public ReplayMaterial(String textureKey,Layer layer){this(textureKey,layer,Foil.NONE);}
    public ReplayMaterial {
        Objects.requireNonNull(textureKey);Objects.requireNonNull(layer);Objects.requireNonNull(foil);
        if(textureKey.length()>256||!textureKey.matches("[a-z0-9_.-]+:[a-z0-9_./-]+")||textureKey.contains("..")||textureKey.contains("://")||textureKey.charAt(textureKey.indexOf(':')+1)=='/')
            throw new IllegalArgumentException("Invalid replay material resource key");
    }
    public boolean translucent(){return layer==Layer.TRANSLUCENT||layer==Layer.FLUID;}
}
