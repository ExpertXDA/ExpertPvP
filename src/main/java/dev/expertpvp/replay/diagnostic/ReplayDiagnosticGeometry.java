package dev.expertpvp.replay.diagnostic;

import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.capture.SceneCoverage;
import dev.expertpvp.replay.p0.ReplayCamera;
import dev.expertpvp.replay.p0.ReplayViewportRenderer;
import dev.expertpvp.replay.p0.ReplayViewportRenderer.MeshData;
import dev.expertpvp.replay.playback.SceneSnapshot;
import dev.expertpvp.replay.playback.ReplayMath;
import dev.expertpvp.replay.playback.SpatialInterpolation;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.material.FluidState;
import org.joml.Matrix4f;
import java.nio.ByteBuffer;
import java.util.*;

/**
 * Diagnostic adapter for actual reopened EPRJ scenes. It only reads the immutable scene and
 * game-provided registries/baked resources; it has no ClientLevel or live Entity reference.
 * Flat materials, fluids and simplified entity rigs are marked as approximations.
 */
public final class ReplayDiagnosticGeometry implements ReplayViewportRenderer.GeometryProvider {
    public static final int HALF_WIDTH=7,MIN_DY=-1,HEIGHT=8,MAX_CELLS=2048;
    private SceneSnapshot scene;
    private Map<TrackRef,SpatialInterpolation.SpatialPose> interpolated=Map.of();
    private final Map<Integer,BlockDefinition> blocks;
    private final Map<Integer,TypeDefinition> types;
    private final Map<Integer,EquipmentDescriptor> equipment;
    private final Map<Integer,BlockState> resolved=new HashMap<>();
    private final Map<SectionPos,Coverage> sectionCoverage=new HashMap<>();
    private final Map<String,BlockGeometry> blockGeometry=new LinkedHashMap<>();
    private final Set<Integer> missing=new HashSet<>();
    private final TreeSet<String> flags=new TreeSet<>();
    private final double focusX,focusY,focusZ;
    private String hash;
    private long renderTimeUs;
    private DiagnosticMesh transparent=new DiagnosticMesh();
    private long nativeQuads,unknownCells,outsideCells,drawnEntities;
    private boolean closed;
    public ReplayDiagnosticGeometry(SceneSnapshot scene,Map<Integer,BlockDefinition> blocks,
                                    Map<Integer,TypeDefinition> types,Map<Integer,EquipmentDescriptor> equipment,
                                    double focusX,double focusY,double focusZ){
        if(!Double.isFinite(focusX)||!Double.isFinite(focusY)||!Double.isFinite(focusZ)||Math.abs(focusX)>30_000_000||Math.abs(focusZ)>30_000_000||Math.abs(focusY)>1_000_000)
            throw new IllegalArgumentException("Diagnostic focus outside safe Minecraft geometry bounds");
        if(blocks.size()>65535||types.size()>4096||equipment.size()>65535)throw new IllegalArgumentException("Diagnostic dictionary cap");
        this.blocks=Map.copyOf(blocks);this.types=Map.copyOf(types);this.equipment=Map.copyOf(equipment);
        this.focusX=focusX;this.focusY=focusY;this.focusZ=focusZ;setSnapshot(scene);
    }
    public void setSnapshot(SceneSnapshot scene){
        if(closed)throw new IllegalStateException("Diagnostic geometry closed");
        if(scene.entities().size()>256)throw new IllegalArgumentException("Diagnostic track cap 256");
        this.scene=Objects.requireNonNull(scene);interpolated=Map.of();sectionCoverage.clear();blockGeometry.clear();hash=scene.canonicalHash();renderTimeUs=scene.stamp().timeUs();
    }
    public void setInterpolatedSnapshots(SceneSnapshot before,SceneSnapshot after,long selectedTimeUs){
        if(selectedTimeUs<before.stamp().timeUs()||selectedTimeUs>after.stamp().timeUs())throw new IllegalArgumentException("Selected time outside diagnostic interval");
        Stamp selected=new Stamp(selectedTimeUs,selectedTimeUs==after.stamp().timeUs()?after.stamp().eventSeq():before.stamp().eventSeq(),before.stamp().clientTickSeq());
        setSnapshot(selected.compareTo(after.stamp())==0?after:before);
        Map<TrackRef,SpatialInterpolation.SpatialPose> poses=new HashMap<>();
        for(TrackRef track:scene.entities().keySet())SpatialInterpolation.between(before,after,track,selected).ifPresent(p->poses.put(track,p));
        interpolated=Map.copyOf(poses);
        renderTimeUs=selectedTimeUs;
        try{
            var digest=java.security.MessageDigest.getInstance("SHA-256");
            hash=HexFormat.of().formatHex(digest.digest((before.canonicalHash()+":"+after.canonicalHash()+":"+selectedTimeUs).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        }catch(java.security.NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}
    }
    public record Diagnostics(String sceneHash,long nativeBlockQuads,long unknownCells,long outsideCells,long drawnEntities,List<String> fidelity){ }
    /** Only actually accepted baked faces; local XYZ float32LE, four vertices (48 bytes) per quad. */
    public record BlockGeometry(int stateId,String blockKey,int quadCount,Bytes positionFloatsLE,boolean translucent,boolean truncated){
        public BlockGeometry{
            Objects.requireNonNull(blockKey);Objects.requireNonNull(positionFloatsLE);
            if(stateId<=1||stateId>65535||quadCount<0||positionFloatsLE.size()!=(long)quadCount*48)throw new IllegalArgumentException("Invalid accepted block geometry evidence");
        }
    }
    public Map<String,BlockGeometry> blockGeometry(){return Map.copyOf(blockGeometry);}
    public Diagnostics diagnostics(){return new Diagnostics(hash,nativeQuads,unknownCells,outsideCells,drawnEntities,fidelity());}
    @Override public String sceneHash(long timeUs){return hash;}
    @Override public List<String> fidelity(){return List.copyOf(flags);}
    private void resetFlags(){
        flags.clear();flags.add("DIAGNOSTIC_CROP_14x14x8");flags.add("FLAT_MATERIALS_NO_TEXTURE_OR_BIOME_TINT");
        flags.add("LIMITED_OWN_ENTITY_RIGS_NO_SKIN");
        if(!scene.gaps().isEmpty())flags.add("GAP_IN_HISTORY");
    }
    private int stateId(int x,int y,int z){
        SectionPos pos=new SectionPos(Math.floorDiv(x,16),Math.floorDiv(y,16),Math.floorDiv(z,16));
        var section=scene.sections().get(pos);
        if(section==null||coverage(pos)==Coverage.OUTSIDE_CAPTURE)return 0;
        return section.cells().stateAt((Math.floorMod(y,16)<<8)|(Math.floorMod(z,16)<<4)|Math.floorMod(x,16));
    }
    private Coverage coverage(SectionPos pos){return sectionCoverage.computeIfAbsent(pos,p->SceneCoverage.section(scene,p));}
    private BlockState resolve(int id){
        if(id<=1)return Blocks.AIR.defaultBlockState();
        BlockState cached=resolved.get(id);if(cached!=null)return cached;
        if(missing.contains(id)){flags.add("UNRESOLVED_RESOURCE");return null;}
        BlockDefinition def=blocks.get(id);
        try{
            if(def==null)throw new IllegalArgumentException("Missing dictionary id");
            Identifier key=Identifier.tryParse(def.key());
            if(key==null||!BuiltInRegistries.BLOCK.containsKey(key))throw new IllegalArgumentException("Missing block resource");
            Block block=BuiltInRegistries.BLOCK.getValue(key);BlockState state=block.defaultBlockState();
            if(def.properties().size()!=block.getStateDefinition().getProperties().size())throw new IllegalArgumentException("Incomplete properties");
            for(var entry:def.properties().entrySet()){
                Property<?> property=block.getStateDefinition().getProperty(entry.getKey());
                if(property==null)throw new IllegalArgumentException("Unknown property");
                state=withProperty(state,property,entry.getValue());
            }
            resolved.put(id,state);return state;
        }catch(RuntimeException ex){missing.add(id);flags.add("UNRESOLVED_RESOURCE");return null;}
    }
    private static <T extends Comparable<T>> BlockState withProperty(BlockState state,Property<T> property,String value){
        T parsed=property.getValue(value).orElseThrow(()->new IllegalArgumentException("Invalid property value"));
        return state.setValue(property,parsed);
    }
    private final BlockGetter recordedBlocks=new BlockGetter(){
        @Override public BlockEntity getBlockEntity(BlockPos pos){return null;}
        @Override public BlockState getBlockState(BlockPos pos){
            BlockState state=resolve(stateId(pos.getX(),pos.getY(),pos.getZ()));
            return state==null?Blocks.AIR.defaultBlockState():state;
        }
        @Override public FluidState getFluidState(BlockPos pos){return getBlockState(pos).getFluidState();}
        @Override public int getHeight(){return 4096;}
        @Override public int getMinY(){return -2048;}
    };
    @Override public MeshData section(ByteBuffer staging){
        resetFlags();nativeQuads=0;unknownCells=0;outsideCells=0;blockGeometry.clear();transparent=new DiagnosticMesh();DiagnosticMesh opaque=new DiagnosticMesh();
        int sx=(int)Math.floor(focusX)-HALF_WIDTH,sz=(int)Math.floor(focusZ)-HALF_WIDTH,sy=(int)Math.floor(focusY)+MIN_DY;
        int count=0;
        for(int y=sy;y<sy+HEIGHT;y++)for(int z=sz;z<sz+2*HALF_WIDTH;z++)for(int x=sx;x<sx+2*HALF_WIDTH;x++){
            if(++count>MAX_CELLS){flags.add("BOUNDS_DEGRADED");break;}
            int id=stateId(x,y,z);if(id==0){
                SectionPos pos=new SectionPos(Math.floorDiv(x,16),Math.floorDiv(y,16),Math.floorDiv(z,16));
                if(coverage(pos)==Coverage.OUTSIDE_CAPTURE)outsideCells++;else unknownCells++;
                continue;
            }if(id==1)continue;
            BlockState state=resolve(id);float px=(float)(x-focusX),py=(float)(y-focusY),pz=(float)(z-focusZ);
            if(state==null){opaque.box(px+.15f,py+.15f,pz+.15f,.7f,.7f,.7f,0xFFE86FB3);
                BlockDefinition definition=blocks.get(id);blockGeometry.put(x+","+y+","+z,new BlockGeometry(id,definition==null?"<unresolved>":definition.key(),0,Bytes.EMPTY,false,false));continue;}
            BlockPos pos=new BlockPos(x,y,z);int color=color(blocks.get(id).key());
            String key=blocks.get(id).key();boolean alpha=key.contains("glass")||key.contains("ice");
            DiagnosticMesh destination=alpha?transparent:opaque;
            int fromFace=destination.quads();boolean blockTruncated=false;
            if(state.getRenderShape()==RenderShape.MODEL){
                var parts=Minecraft.getInstance().getBlockRenderer().getBlockModel(state).collectParts(RandomSource.create(state.getSeed(pos)));
                if(parts.size()>64){flags.add("MODEL_COMPLEXITY_LIMIT");blockGeometry.put(x+","+y+","+z,new BlockGeometry(id,key,0,Bytes.EMPTY,alpha,true));continue;}
                for(var part:parts){
                    blockTruncated|=emit(destination,part.getQuads(null),px,py,pz,alpha?(color&0xffffff)|0x70000000:color);
                    for(Direction direction:Direction.values()){
                        BlockPos adjacent=pos.relative(direction);int neighborId=stateId(adjacent.getX(),adjacent.getY(),adjacent.getZ());
                        BlockState neighbor=neighborId==0?null:resolve(neighborId);
                        if(neighbor==null||Block.shouldRenderFace(state,neighbor,direction))
                            blockTruncated|=emit(destination,part.getQuads(direction),px,py,pz,alpha?(color&0xffffff)|0x70000000:color);
                    }
                }
            }else if(state.hasBlockEntity())flags.add("UNSUPPORTED_BLOCK_ENTITY_VISUAL");
            int toFace=destination.quads();
            blockGeometry.put(x+","+y+","+z,new BlockGeometry(id,key,toFace-fromFace,destination.copyPositionBytes(fromFace,toFace,px,py,pz),alpha,blockTruncated));
            FluidState fluid=state.getFluidState();
            if(!fluid.isEmpty()){
                flags.add("APPROXIMATE_FLUID_NO_FLOW");float h=Math.clamp(fluid.getHeight(recordedBlocks,pos),.01f,1);
                transparent.box(px,py,pz,1,h,1,key.contains("lava")?0xD9F88A35:0xA344C7EF);
            }
            if(state.hasBlockEntity())flags.add("UNSUPPORTED_BLOCK_ENTITY_VISUAL");
        }
        if(unknownCells>0)flags.add("PARTIAL_COVERAGE_UNKNOWN_IS_NOT_AIR");
        if(outsideCells>0)flags.add("OUTSIDE_CAPTURE_RECORDED_BOUNDS");
        if(opaque.truncated()||transparent.truncated())flags.add("MESH_UPLOAD_LIMIT");
        return opaque.write(null,staging);
    }
    private boolean emit(DiagnosticMesh mesh,List<BakedQuad> quads,float x,float y,float z,int color){
        int before=mesh.quads();long dropped=mesh.droppedQuads();
        int n=Math.min(quads.size(),256);if(quads.size()>n)flags.add("MODEL_COMPLEXITY_LIMIT");
        for(int i=0;i<n;i++){
            BakedQuad q=quads.get(i);mesh.quad(q.position0(),q.position1(),q.position2(),q.position3(),x,y,z,color);
        }
        nativeQuads+=mesh.quads()-before;return quads.size()>n||mesh.droppedQuads()!=dropped;
    }
    private static int color(String key){
        if(key.contains("grass"))return 0xFF76A96A;
        if(key.contains("diamond"))return 0xFF73D9E3;
        if(key.contains("gold"))return 0xFFE2C477;
        if(key.contains("glass")||key.contains("ice"))return 0xFF99E4F5;
        if(key.contains("plank")||key.contains("oak")||key.contains("wood"))return 0xFFAD885B;
        if(key.contains("wool"))return 0xFFAC9FD0;
        int v=112+(key.hashCode()&31);return 0xFF000000|v<<16|(v+8)<<8|(v+13);
    }
    @Override public MeshData translucent(long timeUs,ReplayCamera.Snapshot camera,ByteBuffer staging){return transparent.write(camera,staging);}
    @Override public MeshData actors(long timeUs,ReplayCamera.Snapshot camera,ByteBuffer staging){
        if(timeUs!=renderTimeUs)throw new IllegalArgumentException("Diagnostic time requires an actual snapshot or bounded interpolation");
        DiagnosticMesh mesh=new DiagnosticMesh(camera);drawnEntities=0;
        List<EntityState> ordered=new ArrayList<>(scene.entities().values());ordered.sort(Comparator.comparingLong(a->a.track().trackId()));
        for(EntityState entity:ordered){
            if(scene.epoch()==null||entity.epochId()!=scene.epoch().epochId())continue;
            double[] p=position(entity);if(p==null)continue;
            if(Math.abs(p[0]-focusX)>32||Math.abs(p[1]-focusY)>32||Math.abs(p[2]-focusZ)>32){flags.add("ENTITY_OUTSIDE_DIAGNOSTIC_CROP");continue;}
            TypeDefinition type=types.get(entity.typeId());String key=type==null?"unknown":type.typeKey();
            var attachment=visual(entity.track());
            Matrix4f root=new Matrix4f().translate((float)(p[0]-focusX),(float)(p[1]-focusY),(float)(p[2]-focusZ));
            if(key.equals("minecraft:player"))humanoid(mesh,root,entity,timeUs);
            else if(attachment!=null&&attachment.data() instanceof ProjectileVisual projectile)projectile(mesh,root,entity,projectile);
            else if(attachment!=null&&attachment.data() instanceof TntVisual tnt){
                mesh.box(root,-.49f,0,-.49f,.49f,.98f,.49f,0xFFD35D56);
                mesh.box(root,-.5f,.38f,-.5f,.5f,.63f,.5f,0xFFECE6D2);
                if(tnt.fuseRemainingUs()==null)flags.add("UNKNOWN_TNT_FUSE");
            }else if(attachment!=null&&attachment.data() instanceof CrystalVisual crystal){
                Matrix4f m=new Matrix4f(root).translate(0,1,0).rotateY(crystal.rotationPhase()==null?0:crystal.rotationPhase()*(float)(Math.PI*2)).rotateZ(.7854f);
                mesh.box(m,-.32f,-.32f,-.32f,.32f,.32f,.32f,0xFFEA96E8);
                if(crystal.showsBottom())mesh.box(root,-.45f,0,-.45f,.45f,.15f,.45f,0xFF393E4D);
                if(crystal.beamOffset()!=null)flags.add("CRYSTAL_BEAM_NOT_DRAWN");
            }else if(attachment!=null&&attachment.data() instanceof ItemVisual item){
                long age=eAgeUs(entity);float bob=(float)Math.sin(age/500_000.0+item.bobOffset())*.1f+.1f;
                Matrix4f m=new Matrix4f(root).translate(0,bob+.2f,0).rotateY(item.spinPhase()*(float)(Math.PI*2));
                mesh.box(m,-.17f,-.17f,-.035f,.17f,.17f,.035f,0xFF9CDFE1);
                flags.add("APPROXIMATE_ITEM_MODEL");
            }else{
                Bounds bounds=entity.fields().bounds();
                if(bounds==null)bounds=new Bounds(-.3f,0,-.3f,.3f,1,.3f);
                mesh.box(root,bounds.minX(),bounds.minY(),bounds.minZ(),bounds.maxX(),bounds.maxY(),bounds.maxZ(),0xFFC97AAB);
                flags.add("UNSUPPORTED_ENTITY_TYPE:"+key);
            }
            if(entity.fields().fidelityMask()!=null)for(Fidelity fidelity:Fidelity.values())
                if((entity.fields().fidelityMask()&fidelity.bit())!=0)flags.add(fidelity.name());
            if(!mesh.truncated())drawnEntities++;
        }
        if(mesh.truncated())flags.add("MESH_UPLOAD_LIMIT");return mesh.write(null,staging);
    }
    private double[] position(EntityState entity){
        var interpolatedPose=interpolated.get(entity.track());
        if(interpolatedPose!=null)return new double[]{interpolatedPose.x(),interpolatedPose.y(),interpolatedPose.z()};
        if(entity.absolutePose()!=null){var p=entity.absolutePose();return new double[]{p.x(),p.y(),p.z()};}
        if(entity.fields().position()==null||scene.epoch()==null)return null;
        var p=entity.fields().position();var epoch=scene.epoch();
        return new double[]{epoch.originX()+p.xQ()/4096.0,epoch.originY()+p.yQ()/4096.0,epoch.originZ()+p.zQ()/4096.0};
    }
    private VisualAttachment visual(TrackRef track){
        for(int i=scene.visuals().size()-1;i>=0;i--){var v=scene.visuals().get(i);if(track.equals(v.track())&&!(v.attachment().data() instanceof OpaqueVisual))return v.attachment();}
        return null;
    }
    private boolean leftHanded(TrackRef track){
        for(var v:scene.visuals())if(track.equals(v.track())&&v.attachment().adapterKey().equals("expertpvp:humanoid")){
            if(v.attachment().adapterVersion()==1&&v.attachment().data() instanceof OpaqueVisual o&&o.bytes().size()==2&&o.bytes().at(0)==1&&(o.bytes().at(1)&~1)==0)return (o.bytes().at(1)&1)!=0;
            flags.add("UNSUPPORTED_HUMANOID_ADAPTER");
        }
        return false;
    }
    private float yaw(EntityState e,boolean head){
        var interpolatedPose=interpolated.get(e.track());
        Double angle=interpolatedPose==null?null:head?interpolatedPose.headYaw():interpolatedPose.bodyYaw();
        if(angle!=null)return (float)Math.toRadians(angle);
        if(e.absolutePose()!=null)return (head?e.absolutePose().headYaw():e.absolutePose().bodyYaw())*(float)(Math.PI*2/65536);
        var b=e.fields().bodyHead();int units=b!=null?(head?b.headYaw():b.bodyYaw()):e.fields().rotation()!=null?e.fields().rotation().yaw():0;
        return units*(float)(Math.PI*2/65536);
    }
    private void humanoid(DiagnosticMesh mesh,Matrix4f base,EntityState e,long timeUs){
        Pose pose=e.fields().pose()==null?Pose.STANDING:e.fields().pose();boolean crouch=pose==Pose.CROUCHING;
        float drop=crouch?-.18f:0,walk=0,swing=0;Hand swingHand=Hand.NONE;Animation use=null;
        for(Animation a:e.animations()){
            long delta=timeUs-a.startTimeUs();if(delta<0||a.durationUs()>0&&delta>a.durationUs())continue;
            if(a.channel()==AnimationChannel.WALK)walk=(float)Math.sin((a.walkPhase()==null?a.phase():a.walkPhase())*Math.PI*2)*(a.amplitude()==null?0:a.amplitude());
            if(a.channel()==AnimationChannel.SWING){float phase=a.durationUs()==0?a.phase():Math.clamp(a.phase()+delta/(float)a.durationUs(),0,1);swing=-(float)Math.sin(phase*Math.PI)*1.7f;swingHand=a.hand();}
            if(a.channel()==AnimationChannel.USE_ITEM)use=a;
        }
        float bodyYaw=yaw(e,false);Matrix4f root=new Matrix4f(base).rotateY(-bodyYaw);
        if(pose==Pose.SWIMMING||pose==Pose.FALL_FLYING||pose==Pose.SPIN_ATTACK)root.translate(0,.55f,0).rotateX((float)Math.PI/2);
        else if(pose==Pose.SLEEPING||pose==Pose.DYING)root.translate(0,.2f,0).rotateZ((float)Math.PI/2);
        else if(pose!=Pose.STANDING&&pose!=Pose.CROUCHING)flags.add("UNSUPPORTED_POSE:"+pose.name());
        float scale=e.fields().scale()==null?1:Math.clamp(e.fields().scale(),.1f,8);root.scale(scale);
        mesh.box(new Matrix4f(root).translate(0,1.05f+drop,0).rotateX(crouch?.25f:0),-.25f,-.34f,-.13f,.25f,.34f,.13f,0xFF508FAC);
        int pitch=e.absolutePose()!=null?e.absolutePose().pitch():e.fields().rotation()==null?0:e.fields().rotation().pitch();
        var interpolatedPose=interpolated.get(e.track());
        double pitchDegrees=interpolatedPose!=null&&interpolatedPose.pitch()!=null?interpolatedPose.pitch():ReplayMath.pitchDegrees(pitch);
        Matrix4f head=new Matrix4f(root).translate(0,1.62f+drop,0).rotateY(-(yaw(e,true)-bodyYaw)).rotateX((float)Math.toRadians(pitchDegrees));
        mesh.box(head,-.25f,-.25f,-.25f,.25f,.25f,.25f,0xFFDCA981);
        mesh.box(head,-.16f,-.01f,.252f,-.06f,.075f,.27f,0xFF152B3D);mesh.box(head,.06f,-.01f,.252f,.16f,.075f,.27f,0xFF152B3D);
        if(e.equipment().containsKey(EquipmentSlot.HEAD))mesh.box(head,-.28f,.1f,-.28f,.28f,.3f,.28f,0xFF7BCCDB);
        boolean left=leftHanded(e.track());
        for(boolean armLeft:new boolean[]{false,true}){
            Hand hand=armLeft==left?Hand.MAIN:Hand.OFF;
            float angle=armLeft?-walk:walk;if(hand==swingHand)angle+=swing;
            if(use!=null&&use.hand()==hand)angle=use.action()==UseAnimation.BLOCK?-1.1f:-1.5f;
            Matrix4f arm=new Matrix4f(root).translate(armLeft?.35f:-.35f,1.28f+drop,0).rotateX(angle);
            mesh.box(arm,-.115f,-.65f,-.115f,.115f,0,.115f,0xFF6CA5C0);
            Integer descriptor=e.equipment().get(hand==Hand.MAIN?EquipmentSlot.MAINHAND:EquipmentSlot.OFFHAND);
            EquipmentDescriptor item=descriptor==null?null:equipment.get(descriptor);
            if(descriptor!=null&&item==null)flags.add("UNRESOLVED_EQUIPMENT_RESOURCE");
            if(item!=null&&(Boolean.TRUE.equals(item.glint())||item.customModel()!=null||item.itemModel()!=null||item.trim()!=null))flags.add("UNSUPPORTED_EQUIPMENT_COMPONENT_VISUAL");
            if(item!=null)held(mesh,new Matrix4f(arm).translate(0,-.62f,0),item,use!=null&&use.hand()==hand);
        }
        for(boolean legLeft:new boolean[]{false,true})mesh.box(new Matrix4f(root).translate(legLeft?.135f:-.135f,.71f+drop,0).rotateX(legLeft?walk:-walk),-.115f,-.65f,-.115f,.115f,0,.115f,0xFF344B67);
        if(e.equipment().containsKey(EquipmentSlot.CHEST))mesh.box(root,-.27f,.77f+drop,-.15f,.27f,1.4f+drop,.15f,0xFF72B2C2);
        flags.add("APPROXIMATE_EQUIPMENT_AND_ANIMATION_RIG");
    }
    private void held(DiagnosticMesh mesh,Matrix4f hand,EquipmentDescriptor item,boolean using){
        String key=item.itemKey();
        if(key.contains("shield")){mesh.box(new Matrix4f(hand).translate(0,0,.18f),-.29f,-.15f,-.05f,.29f,.57f,.05f,0xFFA78358);return;}
        Matrix4f m=new Matrix4f(hand).rotateX(-1.2f);
        if(key.contains("sword")||key.contains("trident")||key.contains("spear")){
            mesh.box(m,-.035f,-.13f,-.035f,.035f,.1f,.035f,0xFFAB8451);mesh.box(m,-.14f,.05f,-.045f,.14f,.1f,.045f,0xFF849DAD);
            mesh.box(m,-.045f,.1f,-.025f,.045f,.75f,.025f,0xFF8DE7EC);
        }else if(key.contains("bow")){
            mesh.box(m,-.045f,-.2f,-.045f,.045f,.65f,.045f,0xFFBB985E);
            mesh.box(m,.1f,-.2f,-.012f,.12f,.65f,.012f,0xFFECE2C2);
        }else mesh.box(m,-.12f,-.12f,-.08f,.12f,.12f,.08f,item.dyeRgb()==null?0xFFB8B3CD:0xFF000000|item.dyeRgb());
    }
    private void projectile(DiagnosticMesh mesh,Matrix4f base,EntityState e,ProjectileVisual visual){
        var velocity=e.fields().velocity();float yaw=0,pitch=0;
        var pose=interpolated.get(e.track());
        if(pose!=null&&pose.yaw()!=null&&pose.pitch()!=null){yaw=(float)Math.toRadians(pose.yaw());pitch=-(float)Math.toRadians(pose.pitch());}
        else if(e.absolutePose()!=null){yaw=e.absolutePose().yaw()*(float)(Math.PI*2/65536);pitch=-(float)Math.toRadians(ReplayMath.pitchDegrees(e.absolutePose().pitch()));}
        else if(e.fields().rotation()!=null){yaw=e.fields().rotation().yaw()*(float)(Math.PI*2/65536);pitch=-(float)Math.toRadians(ReplayMath.pitchDegrees(e.fields().rotation().pitch()));}
        else if(velocity!=null&&(velocity.xQ()!=0||velocity.yQ()!=0||velocity.zQ()!=0)){
            yaw=(float)Math.atan2(velocity.xQ(),velocity.zQ());pitch=-(float)Math.atan2(velocity.yQ(),Math.hypot(velocity.xQ(),velocity.zQ()));flags.add("ESTIMATED_PROJECTILE_ORIENTATION");
        }else flags.add("UNKNOWN_PROJECTILE_ORIENTATION");
        Matrix4f root=new Matrix4f(base).rotateY(yaw).rotateX(pitch);
        switch(visual.kind()){
            case ARROW,SPECTRAL_ARROW,TRIDENT -> {
                mesh.box(root,-.025f,-.025f,-.45f,.025f,.025f,.45f,0xFFC5B183);
                mesh.box(root,-.08f,-.08f,.34f,.08f,.08f,.52f,visual.kind()==ProjectileKind.TRIDENT?0xFF76DDE3:0xFFE5E9EA);
                mesh.box(root,-.13f,-.015f,-.43f,.13f,.015f,-.23f,0xFFE3D7C1);
            }
            default -> mesh.box(root,-.12f,-.12f,-.12f,.12f,.12f,.12f,visual.kind()==ProjectileKind.ENDER_PEARL?0xFF58ADA4:0xFFD4DDEC);
        }
        flags.add("APPROXIMATE_PROJECTILE_MODEL");
    }
    private static long eAgeUs(EntityState entity){return entity.fields().ageUs()==null?0:entity.fields().ageUs();}
    @Override public void close(){closed=true;scene=null;interpolated=Map.of();sectionCoverage.clear();blockGeometry.clear();resolved.clear();missing.clear();transparent=new DiagnosticMesh();}
}
