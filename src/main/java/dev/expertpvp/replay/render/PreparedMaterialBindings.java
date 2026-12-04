package dev.expertpvp.replay.render;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/** Resource resolution is permitted only in preparation; draw-time lookup cannot load or upload. */
public final class PreparedMaterialBindings<T> {
    private final int cap;
    private final T overflow;
    private final Map<String,T> bindings=new HashMap<>();
    private boolean sealed,limited;
    public PreparedMaterialBindings(int cap,T overflow){
        if(cap<1||cap>1024)throw new IllegalArgumentException("Material binding cap1..1024");
        this.cap=cap;this.overflow=Objects.requireNonNull(overflow);
    }
    public void prepare(String key,Function<String,T> resolver){
        if(sealed)throw new IllegalStateException("Material bindings are already sealed for draw");
        Objects.requireNonNull(key);
        if(bindings.containsKey(key))return;
        if(bindings.size()==cap){limited=true;return;}
        bindings.put(key,Objects.requireNonNull(resolver.apply(key)));
    }
    public void seal(){sealed=true;}
    public T texture(String key){
        if(!sealed)throw new IllegalStateException("Texture preparation is not finished");
        return bindings.getOrDefault(key,overflow);
    }
    public T optionalTexture(String key){
        if(!sealed)throw new IllegalStateException("Texture preparation is not finished");
        return bindings.get(key);
    }
    public int size(){return bindings.size();}
    public boolean limited(){return limited;}
}
