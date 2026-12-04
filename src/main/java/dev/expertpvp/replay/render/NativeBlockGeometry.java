package dev.expertpvp.replay.render;

import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.ItemBlockRenderTypes;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import java.util.List;
import java.util.Set;

/** Copies actual baked positions/UVs and native fluid quads, using recorded neighbours only. */
final class NativeBlockGeometry {
    private static final String ATLAS=TextureAtlas.LOCATION_BLOCKS.toString();
    private final float[] positions=new float[12],uvs=new float[8];
    private final Set<String> fidelity;
    private int cellQuads;
    long nativeQuads,fluidQuads,missingBlocks;
    NativeBlockGeometry(Set<String> fidelity){this.fidelity=fidelity;}
    void cell(RecordedBlockView view,BlockPos pos,double originX,double originY,double originZ,ReplayMeshWriter opaque,ReplayMeshWriter transparent){
        cellQuads=0;int id=view.stateId(pos);BlockState state=view.resolve(id);
        if(state==null){missingBlocks++;missing(pos,originX,originY,originZ,opaque);return;}
        ChunkSectionLayer layer=ItemBlockRenderTypes.getChunkRenderType(state);
        ReplayMaterial material=new ReplayMaterial(ATLAS,switch(layer){case SOLID->ReplayMaterial.Layer.OPAQUE;case CUTOUT->ReplayMaterial.Layer.CUTOUT;case TRANSLUCENT,TRIPWIRE->ReplayMaterial.Layer.TRANSLUCENT;});
        ReplayMeshWriter target=material.translucent()?transparent:opaque;
        float x=(float)(pos.getX()-originX),y=(float)(pos.getY()-originY),z=(float)(pos.getZ()-originZ);
        if(state.getRenderShape()==RenderShape.MODEL){
            var parts=Minecraft.getInstance().getBlockRenderer().getBlockModel(state).collectParts(RandomSource.create(state.getSeed(pos)));
            var offset=state.getOffset(pos);x+=(float)offset.x;y+=(float)offset.y;z+=(float)offset.z;
            if(parts.size()>64){fidelity.add("MODEL_COMPLEXITY_LIMIT");missing(pos,originX,originY,originZ,opaque);return;}
            for(var part:parts){
                if(cellQuads>=1024||target.truncated()){fidelity.add("MODEL_COMPLEXITY_LIMIT");break;}
                quads(view,pos,state,part.getQuads(null),null,target,material,x,y,z);
                for(Direction direction:Direction.values()){
                    BlockPos neighbor=pos.relative(direction);BlockState neighborState=view.getBlockState(neighbor);
                    if(Block.shouldRenderFace(state,neighborState,direction))quads(view,pos,state,part.getQuads(direction),direction,target,material,x,y,z);
                }
            }
        }
        if(!state.getFluidState().isEmpty()){
            ReplayMaterial fluid=new ReplayMaterial(ATLAS,ItemBlockRenderTypes.getRenderLayer(state.getFluidState())==ChunkSectionLayer.SOLID?ReplayMaterial.Layer.OPAQUE:ReplayMaterial.Layer.FLUID);
            ReplayMeshWriter destination=fluid.translucent()?transparent:opaque;int before=destination.quads();
            VertexConsumer consumer=destination.vertexConsumer(fluid);
            float ox=(float)((pos.getX()&~15)-originX),oy=(float)((pos.getY()&~15)-originY),oz=(float)((pos.getZ()&~15)-originZ);
            Minecraft.getInstance().getBlockRenderer().renderLiquid(pos,view,new OffsetConsumer(consumer,ox,oy,oz),state,state.getFluidState());destination.finish();
            fluidQuads+=destination.quads()-before;fidelity.add("NATIVE_MATERIAL_ANIMATION_PHASE_UNRECORDED");
        }
        if(state.hasBlockEntity())fidelity.add("UNSUPPORTED_BLOCK_ENTITY_VISUAL");
    }
    private void quads(RecordedBlockView view,BlockPos pos,BlockState state,List<BakedQuad> quads,Direction cullSide,ReplayMeshWriter mesh,ReplayMaterial material,float x,float y,float z){
        int count=Math.min(quads.size(),Math.min(256,1024-cellQuads));if(count<quads.size())fidelity.add("MODEL_COMPLEXITY_LIMIT");
        for(int i=0;i<count;i++){
            if(mesh.truncated())return;cellQuads++;
            BakedQuad quad=quads.get(i);
            ReplayBlockFaceLight.Offset face=face(quad.direction());float minimum=Float.POSITIVE_INFINITY,maximum=Float.NEGATIVE_INFINITY;
            for(int vertex=0;vertex<4;vertex++){
                var p=quad.position(vertex);positions[vertex*3]=p.x()+x;positions[vertex*3+1]=p.y()+y;positions[vertex*3+2]=p.z()+z;
                float plane=switch(face.axis()){case 0->p.x();case 1->p.y();default->p.z();};minimum=Math.min(minimum,plane);maximum=Math.max(maximum,plane);
                uvs[vertex*2]=UVPair.unpackU(quad.packedUV(vertex));uvs[vertex*2+1]=UVPair.unpackV(quad.packedUV(vertex));
            }
            int color=quad.tintIndex()<0?0xFFFFFFFF:0xFF000000|Minecraft.getInstance().getBlockColors().getColor(state,view,pos,quad.tintIndex());
            int before=mesh.quads();var normal=quad.direction().getUnitVec3f();
            var offset=ReplayBlockFaceLight.sample(face,cullSide==null?null:face(cullSide),minimum,maximum,cullSide==null&&state.isCollisionShapeFullBlock(view,pos));
            BlockPos sample=offset==ReplayBlockFaceLight.Offset.CENTRE?pos:pos.offset(offset.x(),offset.y(),offset.z());
            int light=ReplayBlockFaceLight.packed(view.getBrightness(LightLayer.BLOCK,sample),view.getBrightness(LightLayer.SKY,sample),Math.max(state.getLightEmission(),quad.lightEmission()));
            mesh.quad(material,positions,uvs,color,light,normal.x(),normal.y(),normal.z());
            nativeQuads+=mesh.quads()-before;
        }
    }
    private static ReplayBlockFaceLight.Offset face(Direction direction){return switch(direction){case DOWN->ReplayBlockFaceLight.Offset.DOWN;case UP->ReplayBlockFaceLight.Offset.UP;case NORTH->ReplayBlockFaceLight.Offset.NORTH;case SOUTH->ReplayBlockFaceLight.Offset.SOUTH;case WEST->ReplayBlockFaceLight.Offset.WEST;case EAST->ReplayBlockFaceLight.Offset.EAST;};}
    private void missing(BlockPos pos,double originX,double originY,double originZ,ReplayMeshWriter target){
        float x=(float)(pos.getX()-originX),y=(float)(pos.getY()-originY),z=(float)(pos.getZ()-originZ);
        ReplayPrimitives.box(target,new ReplayMaterial("minecraft:missingno",ReplayMaterial.Layer.OPAQUE),new org.joml.Matrix4f().translate(x,y,z),.1f,.1f,.1f,.9f,.9f,.9f,0xFFFF5ED1,0x00F000F0);
    }
    private record OffsetConsumer(VertexConsumer delegate,float x,float y,float z) implements VertexConsumer {
        public VertexConsumer addVertex(float a,float b,float c){delegate.addVertex(a+x,b+y,c+z);return this;}
        public VertexConsumer setColor(int r,int g,int b,int a){delegate.setColor(r,g,b,a);return this;}
        public VertexConsumer setColor(int color){delegate.setColor(color);return this;}
        public VertexConsumer setUv(float u,float v){delegate.setUv(u,v);return this;}
        public VertexConsumer setUv1(int u,int v){delegate.setUv1(u,v);return this;}
        public VertexConsumer setUv2(int u,int v){delegate.setUv2(u,v);return this;}
        public VertexConsumer setNormal(float a,float b,float c){delegate.setNormal(a,b,c);return this;}
        public VertexConsumer setLineWidth(float width){delegate.setLineWidth(width);return this;}
    }
}
