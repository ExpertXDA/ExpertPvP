package dev.expertpvp.test;

import dev.expertpvp.replay.capture.*;
import dev.expertpvp.replay.capture.platform.ClientCaptureAdapter;
import dev.expertpvp.replay.model.EprjModel.*;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;

import java.util.*;
import java.util.concurrent.CompletableFuture;

/** Test-owned controller. It brackets real Fabric ticks and takes an independent native oracle before sampling. */
public final class ReplayP2Runtime {
    private static boolean registered;
    private static volatile Session active;
    private static long clientTick;
    private ReplayP2Runtime() { }

    public record ActorTruth(UUID uuid,int networkId,String type,double x,double y,double z,float yaw,float pitch,
                             Float bodyYaw,Float headYaw,String pose,String mainItem,String offItem,Boolean leftHanded,boolean self,List<Double> bounds) { }
    public record Observation(String label,Stamp stamp,Map<UUID,ActorTruth> actors,Map<String,String> blocks,
                              String[] sectionCells,SectionPos sectionPosition,AuxTruth auxiliary,Map<String,NativeMesh> geometry,long nativeGameTime) { }
    public record AuxTruth(byte[] blockLight,byte[] skyLight,List<String> biomes) { }
    public record NativeMesh(String state,List<Float> localPositions,int quads) { }

    public static final class Session {
        public final CaptureCoordinator capture;
        public final CaptureSettings settings;
        public ClientCaptureAdapter adapter;
        public CompletableFuture<CaptureResult> finished;
        public String failure="";
        public final Map<String,Observation> observations=new LinkedHashMap<>();
        public final Set<BlockPos> probes=new LinkedHashSet<>();
        public final Set<BlockPos> geometryProbes=new LinkedHashSet<>();
        public final Map<Long,Map<Integer,ActorTruth>> nativeSampleTicks=new LinkedHashMap<>();
        public boolean traceActors;
        private String pending;
        private SectionPos pendingSection;
        private Session(CaptureCoordinator capture,CaptureSettings settings){this.capture=capture;this.settings=settings;}
        public void observeNextTick(String label){observeNextTick(label,null);}
        public void observeNextTick(String label,SectionPos section){pending=label;pendingSection=section;}
        public boolean observed(String label){return observations.containsKey(label);}
        public Observation observation(String label){return Objects.requireNonNull(observations.get(label),"Missing native observation "+label);}
    }

    public static Session create(CaptureSettings settings,FrameSink.Factory factory){
        if(!Minecraft.getInstance().isSameThread())throw new IllegalStateException("Client thread required");
        register();return new Session(new CaptureCoordinator(settings,System::nanoTime,factory),settings);
    }

    public static void attach(Session session,Set<UUID> participants){
        Minecraft mc=Minecraft.getInstance();if(!mc.isSameThread())throw new IllegalStateException("Client thread required");
        if(active!=null)throw new IllegalStateException("A P2 capture controller is already active");
        session.adapter=new ClientCaptureAdapter(mc,session.capture,session.settings);
        session.capture.beginTick(clientTick);
        session.capture.runCaptureWork(()->{session.adapter.start();session.adapter.setParticipants(participants);session.adapter.tick();});
        session.capture.endTick();
        active=session;
    }

    public static CompletableFuture<CaptureResult> finish(Session session,Reason reason){
        if(!Minecraft.getInstance().isSameThread())throw new IllegalStateException("Client thread required");
        if(active==session)active=null;
        if(session.adapter!=null)session.adapter.close();
        if(session.finished==null)session.finished=session.capture.finish(reason);
        return session.finished;
    }

    private static void register(){
        if(registered)return;registered=true;
        ClientTickEvents.START_CLIENT_TICK.register(mc->{
            clientTick++;
            Session session=active;if(session==null)return;
            try{if(session.capture.active())session.capture.beginTick(clientTick);}
            catch(Throwable failure){fail(session,failure);}
        });
        ClientTickEvents.END_CLIENT_TICK.register(mc->{
            Session session=active;if(session==null)return;
            try{
                NativeOracle oracle=session.pending==null&&!session.traceActors?null:oracle(mc,session.probes,session.pendingSection,session.geometryProbes);
                if(session.traceActors&&oracle!=null){Map<Integer,ActorTruth> actors=new LinkedHashMap<>();for(var actor:oracle.actors.values())actors.put(actor.networkId(),actor);session.nativeSampleTicks.put(clientTick,Map.copyOf(actors));while(session.nativeSampleTicks.size()>2048)session.nativeSampleTicks.remove(session.nativeSampleTicks.keySet().iterator().next());}
                if(session.capture.active()){session.capture.runCaptureWork(session.adapter::tick);session.capture.endTick();}
                if(!session.adapter.lastError().isBlank())throw new AssertionError(session.adapter.lastError());
                if(oracle!=null&&session.pending!=null){
                    CaptureContext context=session.capture.context();
                    Observation saved=new Observation(session.pending,new Stamp(context.timeUs(),context.eventSeq(),context.clientTickSeq()),
                        oracle.actors,oracle.blocks,oracle.cells,session.pendingSection,oracle.auxiliary,oracle.geometry,mc.level==null?-1:mc.level.getGameTime());
                    session.observations.put(session.pending,saved);session.pending=null;session.pendingSection=null;
                }
            }catch(Throwable failure){fail(session,failure);}
        });
    }

    private static void fail(Session session,Throwable failure){
        session.failure=failure.toString();
        try{finish(session,Reason.CANCELLED);}catch(Throwable cleanup){session.failure+="; cleanup="+cleanup;}
    }

    private record NativeOracle(Map<UUID,ActorTruth> actors,Map<String,String> blocks,String[] cells,AuxTruth auxiliary,Map<String,NativeMesh> geometry) { }
    private static NativeOracle oracle(Minecraft mc,Set<BlockPos> probes,SectionPos section,Set<BlockPos> geometryProbes){
        Map<UUID,ActorTruth> actors=new LinkedHashMap<>();Map<String,String> blocks=new LinkedHashMap<>();
        if(mc.level==null)return new NativeOracle(Map.of(),Map.of(),null,null,Map.of());
        for(Entity entity:mc.level.entitiesForRendering()){
            LivingEntity living=entity instanceof LivingEntity l?l:null;
            var box=entity.getBoundingBox();double x=entity.getX(),y=entity.getY(),z=entity.getZ();
            actors.put(entity.getUUID(),new ActorTruth(entity.getUUID(),entity.getId(),BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString(),
                entity.getX(),entity.getY(),entity.getZ(),entity.getYRot(),entity.getXRot(),living==null?null:living.yBodyRot,
                living==null?null:living.getYHeadRot(),entity.getPose().name(),living==null?null:item(living.getItemBySlot(EquipmentSlot.MAINHAND)),
                living==null?null:item(living.getItemBySlot(EquipmentSlot.OFFHAND)),living==null?null:living.getMainArm()==HumanoidArm.LEFT,entity==mc.player,
                List.of(box.minX-x,box.minY-y,box.minZ-z,box.maxX-x,box.maxY-y,box.maxZ-z)));
        }
        for(BlockPos position:probes)blocks.put(position.getX()+","+position.getY()+","+position.getZ(),canonical(mc.level.getBlockState(position)));
        String[] cells=null;AuxTruth auxiliary=null;
        if(section!=null){
            cells=new String[4096];BlockPos.MutableBlockPos position=new BlockPos.MutableBlockPos();
            for(int index=0;index<4096;index++){
                position.set(section.x()*16+(index&15),section.y()*16+(index>>>8),section.z()*16+((index>>>4)&15));
                cells[index]=canonical(mc.level.getBlockState(position));
            }
            var nativePos=net.minecraft.core.SectionPos.of(section.x(),section.y(),section.z());
            var light=mc.level.getChunkSource().getLightEngine();
            var block=light.getLayerListener(net.minecraft.world.level.LightLayer.BLOCK).getDataLayerData(nativePos);
            var sky=light.getLayerListener(net.minecraft.world.level.LightLayer.SKY).getDataLayerData(nativePos);
            var chunk=mc.level.getChunkSource().getChunk(section.x(),section.z(),false);
            List<String> biomes=new ArrayList<>();
            if(chunk!=null){var nativeSection=chunk.getSection(chunk.getSectionIndex(section.y()*16));
                for(int y=0;y<4;y++)for(int z=0;z<4;z++)for(int x=0;x<4;x++)
                    biomes.add(nativeSection.getNoiseBiome(x,y,z).unwrapKey().map(key->key.identifier().toString()).orElse("<UNKNOWN>"));}
            auxiliary=new AuxTruth(block==null?null:block.copy().getData(),sky==null?null:sky.copy().getData(),List.copyOf(biomes));
        }
        Map<String,NativeMesh> geometry=new LinkedHashMap<>();
        for(BlockPos pos:geometryProbes){
            BlockState state=mc.level.getBlockState(pos);List<Float> points=new ArrayList<>();int quads=0;
            if(state.getRenderShape()==net.minecraft.world.level.block.RenderShape.MODEL){
                var model=mc.getBlockRenderer().getBlockModel(state);
                for(var part:model.collectParts(net.minecraft.util.RandomSource.create(state.getSeed(pos)))){
                    List<net.minecraft.client.renderer.block.model.BakedQuad> accepted=new ArrayList<>(part.getQuads(null));
                    for(var side:net.minecraft.core.Direction.values())if(net.minecraft.world.level.block.Block.shouldRenderFace(state,mc.level.getBlockState(pos.relative(side)),side))accepted.addAll(part.getQuads(side));
                    for(var quad:accepted){quads++;for(var point:List.of(quad.position0(),quad.position1(),quad.position2(),quad.position3())){points.add(point.x());points.add(point.y());points.add(point.z());}}
                }
            }
            geometry.put(pos.getX()+","+pos.getY()+","+pos.getZ(),new NativeMesh(canonical(state),List.copyOf(points),quads));
        }
        return new NativeOracle(Map.copyOf(actors),Map.copyOf(blocks),cells,auxiliary,Map.copyOf(geometry));
    }

    private static String item(net.minecraft.world.item.ItemStack stack){return stack.isEmpty()?"minecraft:air":BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();}
    @SuppressWarnings({"rawtypes","unchecked"})
    public static String canonical(BlockState state){
        TreeMap<String,String> properties=new TreeMap<>();
        for(var entry:state.getValues().entrySet()){Property property=entry.getKey();properties.put(property.getName(),property.getName(entry.getValue()));}
        StringBuilder key=new StringBuilder(BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString());
        if(!properties.isEmpty()){
            key.append('[');boolean first=true;
            for(var entry:properties.entrySet()){if(!first)key.append(',');first=false;key.append(entry.getKey()).append('=').append(entry.getValue());}
            key.append(']');
        }
        return key.toString();
    }
}
