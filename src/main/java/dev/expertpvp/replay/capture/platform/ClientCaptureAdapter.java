package dev.expertpvp.replay.capture.platform;

import dev.expertpvp.replay.capture.*;
import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.playback.ReplayMath;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.chunk.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Version-specific passive reads. Every live reference is confined here, on the owning client thread. */
public final class ClientCaptureAdapter implements SectionSource,AutoCloseable {
    public record Diagnostics(boolean active,int boundSections,int boundContainers,long commits,long noops,long bulkReplacements,
                              long unloaded,long livenessLosses,long foreignThreadWrites,int entityResident,long entitySamples,
                              long entitySpawns,long entityDespawns,long rejectedEntityCandidates,long unsupportedEntitySamples){}
    private static final int MAX_PENDING=64;
    private final Minecraft mc;
    private final CaptureSink sink;
    private final CaptureSettings settings;
    private final Object registryLock=new Object();
    private final Map<SectionPos,Binding> positions=new HashMap<>();
    private final Map<SectionRef,Binding> references=new HashMap<>();
    private final IdentityHashMap<LevelChunkSection,Binding> sections=new IdentityHashMap<>();
    private final IdentityHashMap<PalettedContainer<?>,Binding> containers=new IdentityHashMap<>();
    private final IdentityHashMap<LevelChunk,List<Binding>> chunks=new IdentityHashMap<>();
    private final IdentityHashMap<Object,Binding> pendingReads=new IdentityHashMap<>();
    private final IdentityHashMap<LevelChunk,List<SectionPos>> pendingChunks=new IdentityHashMap<>();
    private final IdentityHashMap<BlockState,Integer> stateIds=new IdentityHashMap<>();
    private final ArrayDeque<Provenance> provenance=new ArrayDeque<>();
    private List<SectionPos> desiredSections=List.of();
    private final AtomicBoolean foreignMutation=new AtomicBoolean();
    private final ClientEntitySampler entities;
    private final boolean emitStandaloneSelfHealth;
    private ClientLevel level;
    private Entity entryPlayer;
    private boolean started,closed,failed;
    private String lastError="";
    private int centerX=Integer.MIN_VALUE,centerY,centerZ;
    private long commits,noops,bulkReplacements,unloaded,livenessLosses,foreignThreadWrites;
    private static final class Binding {
        final SectionPos position;final LevelChunk chunk;final LevelChunkSection section;final PalettedContainer<BlockState> container;final SectionRef ref;
        boolean blockLightPending,skyLightPending,unsupportedBlockEntityVisual;
        Binding(SectionPos position,LevelChunk chunk,LevelChunkSection section,SectionRef ref,boolean pendingLight){
            this.position=position;this.chunk=chunk;this.section=section;container=section.getStates();this.ref=ref;blockLightPending=pendingLight;skyLightPending=pendingLight;
        }
    }
    public ClientCaptureAdapter(Minecraft minecraft,CaptureSink sink,CaptureSettings settings){
        this(minecraft,sink,settings,true);
    }
    /** Reuse the local health observation from the match timeline when available. */
    public ClientCaptureAdapter(Minecraft minecraft,CaptureSink sink,CaptureSettings settings,boolean emitStandaloneSelfHealth){
        mc=Objects.requireNonNull(minecraft);this.sink=Objects.requireNonNull(sink);this.settings=Objects.requireNonNull(settings);this.emitStandaloneSelfHealth=emitStandaloneSelfHealth;entities=new ClientEntitySampler(this);
    }
    boolean emitStandaloneSelfHealth(){return emitStandaloneSelfHealth;}
    public Optional<TrackRef> capturedTrack(UUID uuid){requireClientThread();return entities.capturedTrack(Objects.requireNonNull(uuid));}
    public Optional<TrackRef> capturedTrack(int networkId){requireClientThread();return entities.capturedTrack(networkId);}
    public Minecraft minecraft(){return mc;}CaptureSink sink(){return sink;}CaptureSettings settings(){return settings;}
    public boolean active(){return started&&!closed&&!failed&&sink.active();}
    public String lastError(){return lastError;}
    public Optional<SectionRef> sectionRef(SectionPos position){requireClientThread();Binding binding=positions.get(position);return binding==null?Optional.empty():Optional.of(binding.ref);}
    public static EpochSpec epochSpec(Minecraft mc,Reason reason,Long roundId){
        if(mc.level==null||mc.player==null)throw new IllegalStateException("Capture needs a live client level/player");
        return new EpochSpec(mc.level.dimension().identifier().toString(),mc.player.getBlockX(),mc.player.getBlockY(),mc.player.getBlockZ(),reason,roundId);
    }
    public void start(){
        requireClientThread();if(started||closed)throw new IllegalStateException("Capture adapter already started/closed");
        if(!sink.active()||mc.level==null||mc.player==null)throw new IllegalStateException("Capture needs an active sink and live world");
        started=true;level=mc.level;entryPlayer=mc.player;
        runObserverWork(()->{ClientCaptureHooks.install(this);blockStateId(Blocks.AIR.defaultBlockState());ensureOrigin();reconcileWindow(true);entities.tick();});
    }
    public void setParticipants(Set<UUID> participants){requireClientThread();entities.participants(participants);}
    /** Controller calls sink.beginTick BEFORE this method and sink.endTick AFTER it. */
    public void tick(){
        requireClientThread();if(!active()){close();return;}runObserverWork(this::tickInternal);
    }
    private void tickInternal(){
        requireClientThread();if(!active()){close();return;}
        if(mc.level==null||mc.player==null){close();return;}
        if(mc.level!=level||mc.player!=entryPlayer){
            Reason reason=mc.level!=level?Reason.WORLD_CHANGE:Reason.TELEPORT;
            resetWorld(reason);
        }
        ensureOrigin();
        if(foreignMutation.getAndSet(false)||!pendingReads.isEmpty()||!pendingChunks.isEmpty()||!provenance.isEmpty()){
            // A foreign-thread mutation or interrupted hook makes continuity unprovable, never an early FULL baseline.
            sink.emit(new GapEvent(GapScope.EPOCH,sink.context().epochId(),null,null,sink.context().timeUs(),null,null,null,Reason.UNSPECIFIED,Quality.PARTIAL));
            invalidateAll(Reason.UNSPECIFIED);pendingReads.clear();pendingChunks.clear();provenance.clear();
        }
        reconcileWindow(false);entities.tick();
    }
    private void resetWorld(Reason reason){
        clearRegistry();entities.reset();level=mc.level;entryPlayer=mc.player;centerX=Integer.MIN_VALUE;
        if(level!=null&&mc.player!=null){var epoch=epochSpec(mc,reason,sink.context().roundId());sink.worldChanged(epoch.dimensionKey(),epoch.originX(),epoch.originY(),epoch.originZ(),reason);}
    }
    private void ensureOrigin(){
        if(mc.player==null)return;CaptureContext c=sink.context();
        try{ReplayMath.quantizePosition(mc.player.getX(),c.originX());ReplayMath.quantizePosition(mc.player.getY(),c.originY());ReplayMath.quantizePosition(mc.player.getZ(),c.originZ());}
        catch(IllegalArgumentException ex){resetWorld(Reason.ORIGIN_RANGE);}
    }
    private void reconcileWindow(boolean force){
        if(!active()||mc.player==null||level==null)return;
        int x=Math.floorDiv(mc.player.getBlockX(),16),y=Math.floorDiv(mc.player.getBlockY(),16),z=Math.floorDiv(mc.player.getBlockZ(),16);
        boolean moved=force||centerX!=x||centerY!=y||centerZ!=z;
        centerX=x;centerY=y;centerZ=z;
        if(moved){
            sink.emit(new VisualEvent(VisualScope.EPOCH,null,null,sink.context().epochId(),CaptureBoundsV1.encode(x,y,z)));
            List<SectionPos> next=new ArrayList<>(144);
            for(int sx=x-3;sx<x+3;sx++)for(int sz=z-3;sz<z+3;sz++)for(int sy=y-2;sy<y+2;sy++)next.add(new SectionPos(sx,sy,sz));
            next.sort(Comparator.comparingInt((SectionPos p)->(p.x()-x)*(p.x()-x)+(p.y()-y)*(p.y()-y)+(p.z()-z)*(p.z()-z))
                .thenComparingInt(SectionPos::y).thenComparingInt(SectionPos::x).thenComparingInt(SectionPos::z));
            desiredSections=List.copyOf(next);
        }
        for(Binding binding:new ArrayList<>(positions.values())){
            if(!inWindow(binding.position)||!live(binding)){
                if(!live(binding))livenessLosses++;forget(binding,true,inWindow(binding.position)?Reason.CHUNK_UNLOAD:Reason.SUPERSEDED);
            }
        }
        // Also probe absent ROI entries, so chunks arriving without a new object callback are eventually bound.
        for(SectionPos position:desiredSections){
            if(positions.containsKey(position))continue;if(positions.size()>=settings.residentSections())return;
            LevelChunk chunk=level.getChunkSource().getChunk(position.x(),position.z(),false);if(chunk!=null)bind(chunk,position,false,false);
        }
    }
    private boolean inWindow(SectionPos pos){return pos.x()>=centerX-3&&pos.x()<centerX+3&&pos.z()>=centerZ-3&&pos.z()<centerZ+3&&pos.y()>=centerY-2&&pos.y()<centerY+2;}
    boolean inRoi(Entity entity){
        if(mc.player==null)return false;
        return Math.abs(entity.getX()-mc.player.getX())<=64&&Math.abs(entity.getY()-mc.player.getY())<=48&&Math.abs(entity.getZ()-mc.player.getZ())<=64;
    }
    boolean owns(Entity entity){return mc.isSameThread()&&entity!=null&&level!=null&&entity.level()==level&&(entity==mc.player||level.getEntity(entity.getId())==entity);}
    private boolean owns(LevelChunk chunk){return level!=null&&chunk!=null&&chunk.getLevel()==level&&mc.level==level;}
    private boolean live(Binding binding){
        if(!owns(binding.chunk))return false;
        var chunkPos=binding.chunk.getPos();if(level.getChunkSource().getChunk(chunkPos.x,chunkPos.z,false)!=binding.chunk)return false;
        int index=binding.position.y()-binding.chunk.getMinSectionY();var all=binding.chunk.getSections();
        return index>=0&&index<all.length&&all[index]==binding.section&&binding.section.getStates()==binding.container;
    }
    private void bind(LevelChunk chunk,SectionPos pos,boolean replacement,boolean pendingLight){
        if(!active()||!owns(chunk)||!inWindow(pos))return;
        int index=pos.y()-chunk.getMinSectionY();var all=chunk.getSections();if(index<0||index>=all.length)return;
        LevelChunkSection section=all[index];Binding previous=positions.get(pos);
        if(previous!=null){if(previous.section==section&&previous.container==section.getStates()&&!replacement)return;forget(previous,false,Reason.CHUNK_REPLACE);replacement=true;}
        if(previous==null&&positions.size()>=settings.residentSections())return;
        SectionRef ref=replacement?sink.replaceSection(pos,this):sink.acquireSection(pos,this);if(ref==null||!active())return;
        Binding binding=new Binding(pos,chunk,section,ref,pendingLight);
        synchronized(registryLock){positions.put(pos,binding);references.put(ref,binding);sections.put(section,binding);containers.put(binding.container,binding);chunks.computeIfAbsent(chunk,key->new ArrayList<>(4)).add(binding);}
    }
    private void forget(Binding binding,boolean unload,Reason reason){
        synchronized(registryLock){positions.remove(binding.position,binding);references.remove(binding.ref,binding);sections.remove(binding.section,binding);containers.remove(binding.container,binding);
            var list=chunks.get(binding.chunk);if(list!=null){list.remove(binding);if(list.isEmpty())chunks.remove(binding.chunk);}}
        if(active()){if(unload){sink.unloadSection(binding.ref,reason);unloaded++;}else sink.invalidateSection(binding.ref,reason);}
    }
    private void invalidateAll(Reason reason){for(var binding:new ArrayList<>(positions.values()))forget(binding,false,reason);centerX=Integer.MIN_VALUE;}
    private void clearRegistry(){synchronized(registryLock){positions.clear();references.clear();sections.clear();containers.clear();chunks.clear();pendingReads.clear();pendingChunks.clear();provenance.clear();desiredSections=List.of();}}
    public int blockStateId(BlockState state){
        requireClientThread();if(!active())return 0;Integer known=stateIds.get(state);if(known!=null)return known;
        if(stateIds.size()>=65535){sink.fail(Reason.QUOTA_REACHED,"Block-state dictionary admission cap65535");return 0;}
        Map<String,String> properties=new TreeMap<>();for(var entry:state.getValues().entrySet())properties.put(entry.getKey().getName(),propertyValue(entry.getKey(),entry.getValue()));
        int id=sink.blockState(BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString(),properties);if(id>0)stateIds.put(state,id);return id;
    }
    @SuppressWarnings({"rawtypes","unchecked"}) private static String propertyValue(Property property,Comparable value){return property.getName(value);}
    @Override public int readCell(SectionRef ref,int localIndex){
        requireClientThread();if(localIndex<0||localIndex>=4096)throw new IllegalArgumentException("Section cell outside16cube");
        Binding binding=references.get(ref);if(!active()||binding==null)return 0;
        BlockState state=binding.section.getBlockState(localIndex&15,localIndex>>>8,(localIndex>>>4)&15);
        if(state.hasBlockEntity())binding.unsupportedBlockEntityVisual=true;
        return blockStateId(state);
    }
    @Override public boolean current(SectionRef ref){requireClientThread();Binding binding=references.get(ref);return active()&&binding!=null&&live(binding);}
    @Override public CaptureAux snapshotAux(SectionRef ref){
        requireClientThread();Binding binding=references.get(ref);if(!active()||binding==null||!live(binding))return CaptureAux.UNKNOWN;
        var pos=net.minecraft.core.SectionPos.of(binding.position.x(),binding.position.y(),binding.position.z());
        var light=level.getChunkSource().getLightEngine();Bytes block=Bytes.EMPTY,sky=Bytes.EMPTY;long flags=0;
        var blockData=binding.blockLightPending?null:light.getLayerListener(LightLayer.BLOCK).getDataLayerData(pos);
        var skyData=binding.skyLightPending?null:light.getLayerListener(LightLayer.SKY).getDataLayerData(pos);
        if(blockData!=null)block=new Bytes(blockData.copy().getData());else flags|=Fidelity.MISSING_BLOCK_LIGHT.bit();
        if(skyData!=null)sky=new Bytes(skyData.copy().getData());else flags|=Fidelity.MISSING_SKY_LIGHT.bit();
        if(binding.unsupportedBlockEntityVisual)flags|=Fidelity.UNSUPPORTED_BLOCK_ENTITY_VISUAL.bit();
        List<String> palette=new ArrayList<>();Map<String,Integer> ids=new LinkedHashMap<>();int[] cells=new int[64];boolean known=true;
        for(int i=0;i<64;i++){
            var biome=binding.section.getNoiseBiome(i&3,i>>>4,(i>>>2)&3).unwrapKey();
            if(biome.isEmpty()){known=false;break;}
            String key=biome.get().identifier().toString();if(key.length()>256){known=false;break;}
            Integer id=ids.get(key);if(id==null){id=ids.size();ids.put(key,id);palette.add(key);}cells[i]=id;
        }
        BiomeData biome=null;
        if(known){int bits=palette.size()<=1?0:32-Integer.numberOfLeadingZeros(palette.size()-1);byte[] packed=new byte[(64*bits+7)/8];
            for(int i=0;i<64;i++)for(int b=0;b<bits;b++)if((cells[i]&(1<<b))!=0){int at=i*bits+b;packed[at>>>3]|=(byte)(1<<(at&7));}
            biome=new BiomeData(palette,bits,new Bytes(packed));
        }else flags|=Fidelity.MISSING_BIOME.bit();
        return new CaptureAux(block,sky,biome,List.of(),flags);
    }
    private Binding observed(PalettedContainer<?> container){
        if(!active())return null;
        synchronized(registryLock){Binding binding=containers.get(container);
            if(binding!=null&&!mc.isSameThread()){foreignThreadWrites++;foreignMutation.set(true);return null;}
            if(binding!=null&&(mc.level!=level||!live(binding)))return null;return binding;}
    }
    void paletteCommit(PalettedContainer<?> container,int index,Object before,Object after){
        Binding binding=observed(container);if(binding==null)return;
        if(before==after){noops++;return;}
        if(!(before instanceof BlockState a)||!(after instanceof BlockState b)||index<0||index>=4096){foreignMutation.set(true);return;}
        int previous=blockStateId(a),next=blockStateId(b);if(!active())return;
        sink.blockCommit(binding.ref,index,previous,next,provenance.isEmpty()?Provenance.CLIENT_OBSERVED:provenance.peek());commits++;
        if(b.hasBlockEntity()&&!binding.unsupportedBlockEntityVisual){binding.unsupportedBlockEntityVisual=true;sink.auxChanged(binding.ref);}
    }
    Object paletteBefore(PalettedContainer<?> container,int index){
        Binding binding=observed(container);if(binding==null)return null;
        if(index<0||index>=4096){foreignMutation.set(true);return null;}
        return binding.section.getBlockState(index&15,index>>>8,(index>>>4)&15);
    }
    void bulkReadHead(Object key){
        if(!active())return;if(!mc.isSameThread()){foreignBulkMutation(key);return;}Binding binding;
        synchronized(registryLock){binding=key instanceof PalettedContainer<?> palette?containers.get(palette):sections.get(key);}
        if(binding==null)return;if(pendingReads.size()>=MAX_PENDING){foreignMutation.set(true);return;}
        pendingReads.put(key,binding);forget(binding,false,Reason.CHUNK_REPLACE);bulkReplacements++;
    }
    void bulkReadReturn(Object key){
        if(!active()||!mc.isSameThread())return;Binding pending=pendingReads.remove(key);if(pending!=null)bind(pending.chunk,pending.position,true,true);
    }
    void chunkBulkHead(LevelChunk chunk){
        if(!active())return;if(!mc.isSameThread()){foreignBulkMutation(chunk);return;}if(!owns(chunk))return;List<Binding> old=chunks.get(chunk);if(old==null)return;
        List<SectionPos> positions=new ArrayList<>(old.size());for(var binding:new ArrayList<>(old)){positions.add(binding.position);forget(binding,false,Reason.CHUNK_REPLACE);}
        if(pendingChunks.size()<MAX_PENDING)pendingChunks.put(chunk,positions);else foreignMutation.set(true);bulkReplacements++;
    }
    void chunkBulkReturn(LevelChunk chunk){
        if(!active()||!mc.isSameThread())return;List<SectionPos> old=pendingChunks.remove(chunk);if(old!=null)for(var position:old)bind(chunk,position,true,true);
    }
    void chunkAvailable(LevelChunk chunk){
        if(!active()||!mc.isSameThread()||!owns(chunk)||mc.player==null)return;int y=Math.floorDiv(mc.player.getBlockY(),16);
        for(int sy=y-2;sy<y+2;sy++)bind(chunk,new SectionPos(chunk.getPos().x,sy,chunk.getPos().z),false,true);
    }
    void chunkUnloaded(LevelChunk chunk){
        if(!active()||!mc.isSameThread())return;var old=chunks.get(chunk);if(old!=null)for(var binding:new ArrayList<>(old))forget(binding,true,Reason.CHUNK_UNLOAD);
    }
    void chunkAuxChanged(LevelChunk chunk){
        if(!active())return;if(!mc.isSameThread()){foreignBulkMutation(chunk);return;}var bindings=chunks.get(chunk);if(bindings!=null)for(var binding:bindings)sink.auxChanged(binding.ref);
    }
    void sectionAuxChanged(LevelChunkSection section){
        if(!active())return;if(!mc.isSameThread()){foreignBulkMutation(section);return;}var binding=sections.get(section);if(binding!=null)sink.auxChanged(binding.ref);
    }
    /** Identity-only foreign-thread notification: no level, section, palette or light contents are read here. */
    private void foreignBulkMutation(Object source){
        synchronized(registryLock){
            if(containers.containsKey(source)||sections.containsKey(source)||chunks.containsKey(source)){
                foreignThreadWrites++;foreignMutation.set(true);
            }
        }
    }
    void lightChanged(net.minecraft.core.SectionPos position,LightLayer layer){
        if(!active()||!mc.isSameThread())return;Binding binding=positions.get(new SectionPos(position.x(),position.y(),position.z()));if(binding==null)return;
        if(layer==LightLayer.BLOCK)binding.blockLightPending=false;else binding.skyLightPending=false;sink.auxChanged(binding.ref);
    }
    void entityAdded(Entity entity){if(active()&&mc.isSameThread())entities.added(entity);}
    void entityRemoved(int id){if(active()&&mc.isSameThread())entities.removed(id);}
    void entityTeleported(int id){if(active()&&mc.isSameThread()){ensureOrigin();entities.teleported(id);}}
    void localPlayerTeleported(){if(active()&&mc.isSameThread()&&mc.player!=null)entityTeleported(mc.player.getId());}
    void enterServerChange(){if(active()&&mc.isSameThread()){if(provenance.size()>=MAX_PENDING)foreignMutation.set(true);else provenance.push(Provenance.SERVER_CONFIRMED);}}
    void exitServerChange(){if(active()&&mc.isSameThread()){if(provenance.isEmpty())foreignMutation.set(true);else provenance.pop();}}
    void viewChanged(){if(active()&&mc.isSameThread())reconcileWindow(false);}
    public Diagnostics diagnostics(){
        var e=entities.diagnostics();return new Diagnostics(active(),positions.size(),containers.size(),commits,noops,bulkReplacements,unloaded,livenessLosses,
            foreignThreadWrites,e.resident(),e.sampled(),e.spawned(),e.despawned(),e.rejected(),e.unsupported());
    }
    void observerFailure(RuntimeException failure){
        if(failed||closed)return;failed=true;lastError=failure.getClass().getSimpleName()+": "+failure.getMessage();ClientCaptureHooks.uninstall(this);
        try{sink.fail(Reason.UNSPECIFIED,lastError);}catch(RuntimeException secondary){failure.addSuppressed(secondary);}
        if(mc.isSameThread()){clearRegistry();stateIds.clear();entities.reset();level=null;entryPlayer=null;}
    }
    boolean clientThread(){return mc.isSameThread();}
    void runObserverWork(Runnable callback){
        try{
            if(!mc.isSameThread()){callback.run();return;}
            sink.runCaptureWork(()->{try{callback.run();}catch(RuntimeException failure){observerFailure(failure);}});
        }catch(RuntimeException failure){observerFailure(failure);}
    }
    private void requireClientThread(){if(!mc.isSameThread())throw new IllegalStateException("Capture live read outside client thread");}
    @Override public void close(){
        requireClientThread();if(closed)return;closed=true;ClientCaptureHooks.uninstall(this);clearRegistry();stateIds.clear();entities.reset();level=null;entryPlayer=null;
    }
}
