package dev.expertpvp.replay.render.resources;

import dev.expertpvp.mixin.ReplayPlayerInfoSkinAccessor;
import dev.expertpvp.mixin.ReplayTextureCacheAccessor;
import dev.expertpvp.replay.render.NativeReplayActors.CachedSkin;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.resources.SkinManager;
import net.minecraft.core.ClientAsset;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.PlayerModelType;
import net.minecraft.world.entity.player.PlayerSkin;
import java.util.*;
import java.util.function.Supplier;

/** Selected existing PlayerInfo/SkinManager-supplier values and already registered textures, no loads. */
public final class ReplayCachedSkinResources {
    public static final int MAX_SELECTED=256;
    public record Snapshot(Map<UUID,CachedSkin> skins,int requested,int uninitialized,int unavailable,int foreignSuppliers,int textureMisses,long resourceGeneration){public Snapshot{skins=Map.copyOf(skins);}}
    private ReplayCachedSkinResources(){}
    /** Both official SkinManager.createLookup lambdas are constant or future.getNow; neither starts loading. */
    public static boolean trustedExistingLookup(Supplier<?> lookup){
        return lookup!=null&&lookup.getClass().isSynthetic()&&lookup.getClass().getNestHost()==SkinManager.class;
    }
    public static boolean isSkinTexturePath(Identifier key){return key.getNamespace().equals("minecraft")&&key.getPath().startsWith("skins/");}
    public static Optional<CachedSkin> selector(String textureKey,boolean downloaded,boolean ready,boolean slim){
        if(!downloaded||!ready||!textureKey.matches("minecraft:skins/[0-9a-f]{40}"))return Optional.empty();
        return Optional.of(new CachedSkin(textureKey,slim));
    }
    /** Read-only registered-map lookup. Unlike TextureManager.getTexture, this cannot create a texture. */
    public static AbstractTexture textureIfPresent(Identifier key){
        Minecraft mc=Minecraft.getInstance();if(!mc.isSameThread())throw new IllegalStateException("Skin texture cache belongs to render owner");
        AbstractTexture texture=((ReplayTextureCacheAccessor)mc.getTextureManager()).expertpvp$registeredTextures().get(key);
        if(texture==null)return null;
        try{
            var view=texture.getTextureView();
            return !view.isClosed()&&!view.texture().isClosed()&&view.getWidth(0)==64&&view.getHeight(0)==64?texture:null;
        }catch(IllegalStateException unavailable){return null;}
    }
    public static Snapshot snapshot(Set<UUID> selected){
        if(selected.size()>MAX_SELECTED)throw new IllegalArgumentException("Selected cached skin cap256");
        Minecraft mc=Minecraft.getInstance();if(!mc.isSameThread())throw new IllegalStateException("Skin snapshot belongs to render owner");
        long generation=ReplayReloadObserver.generation();var connection=mc.getConnection();var result=new LinkedHashMap<UUID,CachedSkin>();
        int uninitialized=0,unavailable=0,foreign=0,textureMiss=0;
        for(UUID uuid:new TreeSet<>(selected)){
            var info=connection==null?null:connection.getPlayerInfo(uuid);
            if(info==null){unavailable++;continue;}
            Supplier<PlayerSkin> lookup=((ReplayPlayerInfoSkinAccessor)info).expertpvp$existingSkinLookup();
            if(lookup==null){uninitialized++;continue;}
            if(!trustedExistingLookup(lookup)){foreign++;continue;}
            try{
                PlayerSkin skin=lookup.get();
                if(skin==null||!(skin.body() instanceof ClientAsset.DownloadedTexture)){unavailable++;continue;}
                // Deliberately do not read the DownloadedTexture URL or profile texture properties.
                Identifier path=skin.body().texturePath();boolean ready=textureIfPresent(path)!=null;
                var value=selector(path.toString(),true,ready,skin.model()==PlayerModelType.SLIM);
                if(value.isPresent())result.put(uuid,value.orElseThrow());else textureMiss++;
            }catch(RuntimeException invalid){unavailable++;}
        }
        if(generation!=ReplayReloadObserver.generation())return new Snapshot(Map.of(),selected.size(),0,selected.size(),0,0,generation);
        return new Snapshot(result,selected.size(),uninitialized,unavailable,foreign,textureMiss,generation);
    }
}
