package dev.expertpvp.replay.render;

import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.playback.SceneSnapshot;
import dev.expertpvp.replay.capture.SceneCoverage;
import net.minecraft.client.renderer.BiomeColors;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Audited read facade for baked-neighbour/colour/fluid routines. Never delegates to a world. */
public final class RecordedBlockView implements BlockAndTintGetter {
    private final SceneSnapshot scene;
    private final Map<Integer,BlockDefinition> definitions;
    private final Map<String,Biome> biomes;
    private final Map<Integer,BlockState> resolved=new HashMap<>();
    private final Set<Integer> missing=new HashSet<>();
    private final Set<String> fidelity;
    public RecordedBlockView(SceneSnapshot scene,Map<Integer,BlockDefinition> definitions,Map<String,Biome> biomes,Set<String> fidelity){
        this.scene=scene;this.definitions=definitions;this.biomes=Map.copyOf(biomes);this.fidelity=fidelity;
        if(biomes.size()>1024)throw new IllegalArgumentException("Biome resource snapshot cap");
    }
    public static SectionPos section(BlockPos p){return new SectionPos(Math.floorDiv(p.getX(),16),Math.floorDiv(p.getY(),16),Math.floorDiv(p.getZ(),16));}
    public static int index(BlockPos p){return Math.floorMod(p.getX(),16)|Math.floorMod(p.getZ(),16)<<4|Math.floorMod(p.getY(),16)<<8;}
    public int stateId(BlockPos pos){var root=scene.sections().get(section(pos));return root==null?0:root.cells().stateAt(index(pos));}
    public BlockState resolve(int id){
        if(id<=1)return Blocks.AIR.defaultBlockState();
        BlockState value=resolved.get(id);if(value!=null)return value;
        if(missing.contains(id)){fidelity.add("MISSING_RESOURCE");return null;}
        try{
            BlockDefinition definition=definitions.get(id);if(definition==null)throw new IllegalArgumentException("Missing dictionary entry");
            Identifier key=Identifier.parse(definition.key());if(!BuiltInRegistries.BLOCK.containsKey(key))throw new IllegalArgumentException("Unknown block");
            BlockState state=BuiltInRegistries.BLOCK.getValue(key).defaultBlockState();
            if(definition.properties().size()!=state.getProperties().size())throw new IllegalArgumentException("Incomplete properties");
            for(var entry:definition.properties().entrySet()){
                Property<?> property=state.getBlock().getStateDefinition().getProperty(entry.getKey());
                if(property==null)throw new IllegalArgumentException("Unknown property");state=property(state,property,entry.getValue());
            }
            resolved.put(id,state);return state;
        }catch(RuntimeException invalid){missing.add(id);fidelity.add("MISSING_RESOURCE");return null;}
    }
    private static <T extends Comparable<T>> BlockState property(BlockState state,Property<T> property,String text){return state.setValue(property,property.getValue(text).orElseThrow());}
    @Override public BlockState getBlockState(BlockPos pos){
        int id=stateId(pos);if(id==0)fidelity.add(SceneCoverage.section(scene,section(pos))==Coverage.OUTSIDE_CAPTURE?"OUTSIDE_CAPTURE_RECORDED_BOUNDS":"PARTIAL_COVERAGE_UNKNOWN_NEIGHBOUR");
        BlockState value=resolve(id);return value==null?Blocks.AIR.defaultBlockState():value;
    }
    @Override public FluidState getFluidState(BlockPos pos){return getBlockState(pos).getFluidState();}
    @Override public BlockEntity getBlockEntity(BlockPos pos){return null;}
    @Override public int getHeight(){return 2_000_000;}
    @Override public int getMinY(){return -1_000_000;}
    @Override public float getShade(Direction face,boolean shade){
        if(!shade)return 1;return switch(face){case DOWN->.5f;case UP->1;case NORTH,SOUTH->.8f;case WEST,EAST->.6f;};
    }
    /** Native fluid code's light helpers use our overridden scalar accessors; simulation is forbidden. */
    @Override public LevelLightEngine getLightEngine(){throw new UnsupportedOperationException("Replay has recorded light only");}
    @Override public int getBrightness(LightLayer layer,BlockPos pos){
        var root=scene.sections().get(section(pos));
        Bytes bytes=root==null?Bytes.EMPTY:layer==LightLayer.BLOCK?root.sourcePage().blockLight():root.sourcePage().skyLight();
        if(bytes.size()!=2048){fidelity.add(layer==LightLayer.BLOCK?"MISSING_BLOCK_LIGHT_PREVIEW":"MISSING_SKY_LIGHT_PREVIEW");return 15;}
        int index=index(pos);return (bytes.at(index>>>1)>>>((index&1)*4))&15;
    }
    @Override public int getRawBrightness(BlockPos pos,int skyDarken){return Math.max(getBrightness(LightLayer.BLOCK,pos),getBrightness(LightLayer.SKY,pos)-skyDarken);}
    public int packedLight(BlockPos pos,int emission){return Math.max(emission,getBrightness(LightLayer.BLOCK,pos))*16|getBrightness(LightLayer.SKY,pos)*16<<16;}
    @Override public int getBlockTint(BlockPos pos,ColorResolver resolver){
        int x=pos.getX(),y=pos.getY(),z=pos.getZ();
        Biome center=recordedBiome(x,y,z);
        if(center==null){
            fidelity.add("MISSING_BIOME_TINT_PREVIEW");
            return resolver==BiomeColors.WATER_COLOR_RESOLVER?0x3F76E4:resolver==BiomeColors.FOLIAGE_COLOR_RESOLVER?0x77AB2F:resolver==BiomeColors.DRY_FOLIAGE_COLOR_RESOLVER?0xA2955C:0x91BD59;
        }
        fidelity.add("APPROXIMATE_BIOME_BLEND");
        int color=resolver.getColor(center,x,z);
        // The recorded biome grid has one sample per four blocks. Blend between its centers.
        int right=Math.floorMod(x-2,4),bottom=Math.floorMod(z-2,4);
        int leftX=x-right,topZ=z-bottom;
        int red=0,green=0,blue=0;
        for(int dz=0;dz<2;dz++)for(int dx=0;dx<2;dx++){
            int weight=(dx==0?4-right:right)*(dz==0?4-bottom:bottom);
            if(weight==0)continue;
            int sampleX=leftX+dx*4,sampleZ=topZ+dz*4;
            boolean inCenterCell=(x>>2)==(sampleX>>2)&&(z>>2)==(sampleZ>>2);
            Biome sample=inCenterCell?center:recordedBiome(sampleX,y,sampleZ);
            int tint=sample==null||sample==center?color:resolver.getColor(sample,x,z);
            red+=(tint>>16&255)*weight;green+=(tint>>8&255)*weight;blue+=(tint&255)*weight;
        }
        return ((red+8)>>4)<<16|((green+8)>>4)<<8|(blue+8)>>4;
    }

    private Biome recordedBiome(int x,int y,int z){
        var root=scene.sections().get(new SectionPos(x>>4,y>>4,z>>4));
        if(root==null)return null;
        BiomeData data=root.sourcePage().biome();
        if(data==null)return null;
        if(data.palette().size()==1)return biomes.get(data.palette().getFirst());
        int local=(x>>2&3)|(z>>2&3)<<2|(y>>2&3)<<4;
        int bit=local*data.bits(),paletteIndex=0;
        for(int i=0;i<data.bits();i++){int offset=bit+i;if((offset>>>3)<data.packed().size())paletteIndex|=((data.packed().at(offset>>>3)>>(offset&7))&1)<<i;}
        return paletteIndex<data.palette().size()?biomes.get(data.palette().get(paletteIndex)):null;
    }
}
