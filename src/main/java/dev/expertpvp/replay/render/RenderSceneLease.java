package dev.expertpvp.replay.render;

import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.playback.SceneSnapshot;
import dev.expertpvp.replay.playback.WorldContentIdentity;
import java.util.Map;
import java.util.Objects;

/** Strong immutable render input. Release is idempotent and must enqueue, never join a worker. */
public final class RenderSceneLease implements AutoCloseable {
    private final SceneSnapshot before,after;
    private final Stamp selected;
    private final Map<Integer,BlockDefinition> blocks;
    private final Map<Integer,TypeDefinition> types;
    private final Map<Integer,EquipmentDescriptor> equipment;
    private final double originX,originY,originZ;
    private final AutoCloseable release;
    private final Map<TrackRef,Stamp> beforeSpatialStamps,afterSpatialStamps;
    private final String beforeHash,afterHash;
    private final WorldContentIdentity worldIdentity;
    private boolean closed,closing;
    public RenderSceneLease(SceneSnapshot before,SceneSnapshot after,Stamp selected,Map<Integer,BlockDefinition> blocks,
                            Map<Integer,TypeDefinition> types,Map<Integer,EquipmentDescriptor> equipment,
                            double originX,double originY,double originZ,AutoCloseable release){
        this(before,after,selected,blocks,types,equipment,originX,originY,originZ,Map.of(),Map.of(),release);
    }
    public RenderSceneLease(SceneSnapshot before,SceneSnapshot after,Stamp selected,Map<Integer,BlockDefinition> blocks,
                            Map<Integer,TypeDefinition> types,Map<Integer,EquipmentDescriptor> equipment,
                            double originX,double originY,double originZ,Map<TrackRef,Stamp> beforeSpatialStamps,
                            Map<TrackRef,Stamp> afterSpatialStamps,AutoCloseable release){
        this(before,after,selected,blocks,types,equipment,originX,originY,originZ,beforeSpatialStamps,afterSpatialStamps,
            before.canonicalHash(),after==null?null:after.canonicalHash(),release);
    }
    /** Production constructor: hashes are calculated by the reader worker before client publication. */
    public RenderSceneLease(SceneSnapshot before,SceneSnapshot after,Stamp selected,Map<Integer,BlockDefinition> blocks,
                            Map<Integer,TypeDefinition> types,Map<Integer,EquipmentDescriptor> equipment,
                            double originX,double originY,double originZ,String beforeHash,String afterHash,AutoCloseable release){
        this(before,after,selected,blocks,types,equipment,originX,originY,originZ,Map.of(),Map.of(),beforeHash,afterHash,null,release);
    }
    public RenderSceneLease(SceneSnapshot before,SceneSnapshot after,Stamp selected,Map<Integer,BlockDefinition> blocks,
                            Map<Integer,TypeDefinition> types,Map<Integer,EquipmentDescriptor> equipment,
                            double originX,double originY,double originZ,String beforeHash,String afterHash,WorldContentIdentity worldIdentity,AutoCloseable release){
        this(before,after,selected,blocks,types,equipment,originX,originY,originZ,Map.of(),Map.of(),beforeHash,afterHash,worldIdentity,release);
    }
    public RenderSceneLease(SceneSnapshot before,SceneSnapshot after,Stamp selected,Map<Integer,BlockDefinition> blocks,
                            Map<Integer,TypeDefinition> types,Map<Integer,EquipmentDescriptor> equipment,
                            double originX,double originY,double originZ,Map<TrackRef,Stamp> beforeSpatialStamps,
                            Map<TrackRef,Stamp> afterSpatialStamps,String beforeHash,String afterHash,AutoCloseable release){
        this(before,after,selected,blocks,types,equipment,originX,originY,originZ,beforeSpatialStamps,afterSpatialStamps,beforeHash,afterHash,null,release);
    }
    public RenderSceneLease(SceneSnapshot before,SceneSnapshot after,Stamp selected,Map<Integer,BlockDefinition> blocks,
                            Map<Integer,TypeDefinition> types,Map<Integer,EquipmentDescriptor> equipment,
                            double originX,double originY,double originZ,Map<TrackRef,Stamp> beforeSpatialStamps,
                            Map<TrackRef,Stamp> afterSpatialStamps,String beforeHash,String afterHash,WorldContentIdentity worldIdentity,AutoCloseable release){
        this.before=Objects.requireNonNull(before);this.after=after;this.selected=Objects.requireNonNull(selected);
        if(after!=null&&before.stamp().compareTo(after.stamp())>0)throw new IllegalArgumentException("Reversed scene interval");
        if(blocks.size()>65535||types.size()>4096||equipment.size()>65535)throw new IllegalArgumentException("Render dictionary caps");
        if(!Double.isFinite(originX)||!Double.isFinite(originY)||!Double.isFinite(originZ)||Math.abs(originX)>30_000_000||Math.abs(originZ)>30_000_000||Math.abs(originY)>1_000_000)
            throw new IllegalArgumentException("Unsafe render origin");
        this.blocks=Map.copyOf(blocks);this.types=Map.copyOf(types);this.equipment=Map.copyOf(equipment);
        this.originX=originX;this.originY=originY;this.originZ=originZ;this.release=Objects.requireNonNull(release);
        if(beforeSpatialStamps.size()>256||afterSpatialStamps.size()>256)throw new IllegalArgumentException("Spatial stamp cap256");
        this.beforeSpatialStamps=Map.copyOf(beforeSpatialStamps);this.afterSpatialStamps=Map.copyOf(afterSpatialStamps);
        if(beforeHash==null||!beforeHash.matches("[0-9a-f]{64}")||(after==null)!=(afterHash==null)||afterHash!=null&&!afterHash.matches("[0-9a-f]{64}"))throw new IllegalArgumentException("Scene hash contract");
        this.beforeHash=beforeHash;this.afterHash=afterHash;
        this.worldIdentity=worldIdentity;
    }
    public SceneSnapshot before(){return before;}public SceneSnapshot after(){return after;}public Stamp selected(){return selected;}
    public Map<Integer,BlockDefinition> blocks(){return blocks;}public Map<Integer,TypeDefinition> types(){return types;}
    public Map<Integer,EquipmentDescriptor> equipment(){return equipment;}
    public double originX(){return originX;}public double originY(){return originY;}public double originZ(){return originZ;}
    public Map<TrackRef,Stamp> beforeSpatialStamps(){return beforeSpatialStamps;}public Map<TrackRef,Stamp> afterSpatialStamps(){return afterSpatialStamps;}
    public String beforeHash(){return beforeHash;}public String afterHash(){return afterHash;}
    public WorldContentIdentity worldIdentity(){return worldIdentity;}
    public synchronized boolean closed(){return closed;}
    @Override public void close(){
        synchronized(this){if(closed||closing)return;closing=true;}
        try{release.close();synchronized(this){closed=true;}}
        catch(RuntimeException ex){throw ex;}catch(Exception ex){throw new IllegalStateException("Render scene lease release failed",ex);}
        finally{synchronized(this){closing=false;}}
    }
}
