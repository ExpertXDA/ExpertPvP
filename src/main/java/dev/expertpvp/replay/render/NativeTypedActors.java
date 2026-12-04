package dev.expertpvp.replay.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.p0.ReplayCamera;
import dev.expertpvp.replay.playback.SpatialInterpolation;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.model.object.projectile.ArrowModel;
import net.minecraft.client.model.object.projectile.TridentModel;
import net.minecraft.client.model.object.crystal.EndCrystalModel;
import net.minecraft.client.renderer.entity.state.ArrowRenderState;
import net.minecraft.client.renderer.entity.state.EndCrystalRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.level.block.Blocks;
import org.joml.Matrix4f;
import java.util.*;

/** Native owned projectile/crystal models and item/block resource selectors, with typed limitations. */
final class NativeTypedActors implements AutoCloseable {
    private final NativeReplayActors items;
    private ArrowModel arrow;private TridentModel trident;private EndCrystalModel crystal;
    NativeTypedActors(NativeReplayActors items,Set<String> ignored){this.items=items;}
    void render(RenderSceneLease lease,Map<TrackRef,SpatialInterpolation.SpatialPose> poses,long timeUs,ReplayCamera.Snapshot camera,
                ReplayMeshWriter output,Set<String> fidelity,long deadline){
        Map<TrackRef,VisualData> visuals=new HashMap<>();
        for(var visual:lease.before().visuals())if(visual.track()!=null&&!(visual.attachment().data() instanceof OpaqueVisual))visuals.put(visual.track(),visual.attachment().data());
        var order=new ArrayList<>(lease.before().entities().values());order.sort(Comparator.comparing(EntityState::track,dev.expertpvp.replay.playback.SceneSnapshot.TRACK_ORDER));
        RecordedBlockView view=new RecordedBlockView(lease.before(),lease.blocks(),Map.of(),fidelity);
        for(EntityState entity:order){
            var type=lease.types().get(entity.typeId());if(type==null)continue;
            if(type.adapterKey().equals("expertpvp:player")||type.adapterKey().equals("expertpvp:living_common"))continue;
            if(System.nanoTime()>=deadline){fidelity.add("TYPED_ACTOR_WORK_PENDING");break;}
            var position=poses.get(entity.track());if(position==null){fidelity.add("UNKNOWN_ACTOR_POSITION");continue;}
            PoseStack pose=new PoseStack();pose.translate(position.x()-lease.originX(),position.y()-lease.originY(),position.z()-lease.originZ());
            int light=view.packedLight(BlockPos.containing(position.x(),position.y(),position.z()),0);
            VisualData visual=visuals.get(entity.track());
            if(visual!=null)fidelity.add("UNKNOWN_TYPED_VISUAL_SAMPLE_CLOCK");
            if(visual instanceof ProjectileVisual projectile)projectile(lease,entity,position,projectile,pose,timeUs,camera,light,output,fidelity);
            else if(visual instanceof TntVisual tnt)tnt(lease,entity,tnt,pose,timeUs,light,view,output,fidelity);
            else if(visual instanceof CrystalVisual data)crystal(entity,data,pose,timeUs,light,output,fidelity);
            else if(visual instanceof ItemVisual data)item(lease,entity,data,pose,timeUs,light,output,fidelity);
            else{
                fidelity.add("UNSUPPORTED_ENTITY_TYPE:"+type.typeKey());
                Bounds bounds=entity.fields().bounds();float width=bounds==null?.5f:Math.clamp(bounds.maxX()-bounds.minX(),.1f,4),height=bounds==null?1:Math.clamp(bounds.maxY()-bounds.minY(),.1f,4);
                ReplayPrimitives.box(output,new ReplayMaterial("minecraft:missingno",ReplayMaterial.Layer.OPAQUE),pose.last().pose(),-width/2,0,-width/2,width/2,height,width/2,0xFFE15DA5,light);
            }
            output.finish();if(output.truncated()){fidelity.add("TYPED_ACTOR_MESH_CAP_PARTIAL");break;}
        }
    }
    private void projectile(RenderSceneLease lease,EntityState entity,SpatialInterpolation.SpatialPose recorded,ProjectileVisual data,PoseStack pose,long timeUs,
                            ReplayCamera.Snapshot camera,int light,ReplayMeshWriter output,Set<String> fidelity){
        float yaw,pitch;
        if(recorded.yaw()!=null&&recorded.pitch()!=null){yaw=recorded.yaw().floatValue();pitch=recorded.pitch().floatValue();}
        else if(entity.fields().velocity()!=null){
            Velocity v=entity.fields().velocity();yaw=(float)Math.toDegrees(Math.atan2(v.xQ(),v.zQ()));pitch=(float)Math.toDegrees(Math.atan2(v.yQ(),Math.hypot(v.xQ(),v.zQ())));fidelity.add("APPROXIMATE_PROJECTILE_ORIENTATION_FROM_VELOCITY");
        }else{yaw=pitch=0;fidelity.add("UNKNOWN_PROJECTILE_ORIENTATION");}
        if(data.kind()==ProjectileKind.ARROW||data.kind()==ProjectileKind.SPECTRAL_ARROW){
            if(arrow==null)arrow=new ArrowModel(Minecraft.getInstance().getEntityModels().bakeLayer(ModelLayers.ARROW));
            var state=new ArrowRenderState();state.xRot=pitch;state.yRot=yaw;state.shake=RecordedTypedAnimation.arrowShake(data);
            pose.mulPose(Axis.YP.rotationDegrees(yaw-90));pose.mulPose(Axis.ZP.rotationDegrees(pitch));arrow.setupAnim(state);
            String key=data.kind()==ProjectileKind.SPECTRAL_ARROW?"spectral_arrow":"arrow";
            arrow.renderToBuffer(pose,output.vertexConsumer(new ReplayMaterial("minecraft:textures/entity/projectiles/"+key+".png",ReplayMaterial.Layer.CUTOUT)),light,OverlayTexture.NO_OVERLAY);output.finish();
            if(data.tipped())fidelity.add("UNKNOWN_TIPPED_ARROW_COLOUR");
        }else if(data.kind()==ProjectileKind.TRIDENT){
            if(trident==null)trident=new TridentModel(Minecraft.getInstance().getEntityModels().bakeLayer(ModelLayers.TRIDENT));
            pose.mulPose(Axis.YP.rotationDegrees(yaw-90));pose.mulPose(Axis.ZP.rotationDegrees(pitch+90));
            var foil=data.foil()?ReplayMaterial.Foil.ITEM:ReplayMaterial.Foil.NONE;
            trident.renderToBuffer(pose,output.vertexConsumer(new ReplayMaterial(TridentModel.TEXTURE.toString(),ReplayMaterial.Layer.CUTOUT,foil)),light,OverlayTexture.NO_OVERLAY);output.finish();
        }else{
            EquipmentDescriptor descriptor=data.descriptorId()==null?null:lease.equipment().get(data.descriptorId());
            if(descriptor==null){
                String key=switch(data.kind()){case ENDER_PEARL->"ender_pearl";case SNOWBALL->"snowball";case EGG->"egg";default->"fire_charge";};
                descriptor=new EquipmentDescriptor("minecraft:"+key,1,null,null,null,null,data.foil(),null,null);
                fidelity.add("APPROXIMATE_PROJECTILE_ITEM_FALLBACK:"+data.kind());
            }
            pose.mulPose(Axis.YP.rotationDegrees(-camera.yaw()));pose.mulPose(Axis.XP.rotationDegrees(camera.pitch()));
            items.renderItem(descriptor,ItemDisplayContext.FIXED,pose,light,(int)entity.track().trackId(),output,fidelity);
        }
    }
    private void tnt(RenderSceneLease lease,EntityState entity,TntVisual data,PoseStack pose,long timeUs,int light,RecordedBlockView view,ReplayMeshWriter output,Set<String> fidelity){
        var state=data.blockStateId()==null?Blocks.TNT.defaultBlockState():view.resolve(data.blockStateId());
        if(state==null){state=Blocks.TNT.defaultBlockState();fidelity.add("MISSING_TNT_BLOCK_RESOURCE");}
        var fuse=RecordedTypedAnimation.tntRemainingUs(data);if(fuse.isEmpty())fidelity.add("UNKNOWN_TNT_FUSE");double remaining=fuse.orElse(500_000);
        float swell=(float)Math.clamp(1-remaining/500_000,0,1);swell*=swell;swell*=swell;float scale=1+.3f*swell;
        pose.translate(0,.5,0);pose.scale(scale,scale,scale);pose.translate(-.5,-.5,-.5);
        var material=new ReplayMaterial(TextureAtlas.LOCATION_BLOCKS.toString(),ReplayMaterial.Layer.CUTOUT);
        var parts=Minecraft.getInstance().getBlockRenderer().getBlockModel(state).collectParts(RandomSource.create(state.getSeed(BlockPos.ZERO)));
        if(parts.size()>64){fidelity.add("TNT_MODEL_COMPLEXITY_LIMIT");return;}
        int quadRemaining=1024;
        for(var part:parts){
            quadRemaining-=entityQuads(part.getQuads(null),pose,light,output,material,quadRemaining,fidelity);
            for(Direction direction:Direction.values())quadRemaining-=entityQuads(part.getQuads(direction),pose,light,output,material,quadRemaining,fidelity);
            if(quadRemaining==0||output.truncated()){fidelity.add("TNT_MODEL_COMPLEXITY_LIMIT");break;}
        }
        fidelity.add("UNSUPPORTED_TNT_WHITE_OVERLAY");
    }
    private static int entityQuads(List<net.minecraft.client.renderer.block.model.BakedQuad> quads,PoseStack pose,int light,
                                   ReplayMeshWriter output,ReplayMaterial material,int remaining,Set<String> fidelity){
        int count=Math.min(quads.size(),Math.min(256,remaining));if(count<quads.size())fidelity.add("TNT_MODEL_COMPLEXITY_LIMIT");
        for(int i=0;i<count;i++){if(output.truncated())return i;output.vertexConsumer(material).putBulkData(pose.last(),quads.get(i),1,1,1,1,light,OverlayTexture.NO_OVERLAY);output.finish();}
        return count;
    }
    private void crystal(EntityState entity,CrystalVisual data,PoseStack pose,long timeUs,int light,ReplayMeshWriter output,Set<String> fidelity){
        if(crystal==null)crystal=new EndCrystalModel(Minecraft.getInstance().getEntityModels().bakeLayer(ModelLayers.END_CRYSTAL));
        var state=new EndCrystalRenderState();state.showsBottom=data.showsBottom();
        state.ageInTicks=RecordedTypedAnimation.crystalAgeTicks(entity,data);fidelity.add("APPROXIMATE_CRYSTAL_PHASE");
        pose.pushPose();pose.scale(2,2,2);pose.translate(0,-.5,0);crystal.setupAnim(state);
        crystal.renderToBuffer(pose,output.vertexConsumer(new ReplayMaterial("minecraft:textures/entity/end_crystal/end_crystal.png",ReplayMaterial.Layer.CUTOUT)),light,OverlayTexture.NO_OVERLAY);output.finish();pose.popPose();
        if(data.beamOffset()!=null){
            Vector3 v=data.beamOffset();double length=Math.sqrt(v.x()*v.x()+v.y()*v.y()+v.z()*v.z());
            if(length>0&&length<=4096){
                Matrix4f matrix=new Matrix4f(pose.last().pose()).rotateY((float)Math.atan2(v.x(),v.z())).rotateX((float)-Math.atan2(v.y(),Math.hypot(v.x(),v.z())));
                ReplayPrimitives.box(output,new ReplayMaterial("minecraft:textures/entity/end_crystal/end_crystal_beam.png",ReplayMaterial.Layer.TRANSLUCENT),matrix,-.035f,-.035f,0,.035f,.035f,(float)length,0xAFFFFFFF,light);
            }
            fidelity.add("APPROXIMATE_CRYSTAL_BEAM_ADAPTER");
        }
    }
    private void item(RenderSceneLease lease,EntityState entity,ItemVisual data,PoseStack pose,long timeUs,int light,ReplayMeshWriter output,Set<String> fidelity){
        EquipmentDescriptor descriptor=lease.equipment().get(data.descriptorId());if(descriptor==null){fidelity.add("MISSING_DROPPED_ITEM_DESCRIPTOR");return;}
        double age=RecordedTypedAnimation.itemAgeTicks(entity);if(entity.fields().ageUs()==null)fidelity.add("UNKNOWN_ITEM_AGE");
        pose.translate(0,Math.sin(age/10+data.bobOffset())*.1+.1,0);
        pose.mulPose(Axis.YP.rotation((float)RecordedTypedAnimation.itemSpinRadians(data)));
        RandomSource random=RandomSource.create(data.seed());int copies=Math.clamp(data.renderedCopies(),1,5);
        for(int i=0;i<copies;i++){
            pose.pushPose();if(i>0)pose.translate((random.nextFloat()*2-1)*.15,(random.nextFloat()*2-1)*.15,(random.nextFloat()*2-1)*.15);
            items.renderItem(descriptor,ItemDisplayContext.GROUND,pose,light,data.seed(),output,fidelity);pose.popPose();
        }
        fidelity.add("APPROXIMATE_ITEM_CLUSTER_OFFSETS");
    }
    @Override public void close(){arrow=null;trident=null;crystal=null;}
}
