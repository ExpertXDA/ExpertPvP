package dev.expertpvp.replay.render;

import com.mojang.blaze3d.systems.RenderSystem;
import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.p0.ReplayCamera;
import dev.expertpvp.replay.p0.ReplayViewportRenderer;
import dev.expertpvp.replay.playback.SceneSnapshot;
import dev.expertpvp.replay.playback.SpatialInterpolation;
import dev.expertpvp.replay.storage.ByteBudget;
import dev.expertpvp.replay.storage.EprjException;
import net.minecraft.client.resources.model.EquipmentClientInfo;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.equipment.EquipmentAsset;
import net.minecraft.world.level.biome.Biome;
import java.nio.ByteBuffer;
import java.util.*;

/** Per-section content-keyed native meshes. Reader reconstruction never resets unchanged work. */
public final class ReplayWorldGeometry implements ReplayViewportRenderer.TexturedGeometryProvider {
    public static final long MANAGED_ENVELOPE_BYTES=12L*1024*1024;
    public static final int MAX_CELLS_PER_FRAME=2048,MAX_SECTION_BYTES=512*1024;
    public static final long COOPERATIVE_NANOS=1_000_000;
    private final ByteBudget.Reservation reservation;
    private final Map<String,Biome> biomes;
    private final NativeReplayActors actors;
    private final NativeTypedActors typed;
    private final TreeSet<String> worldFlags=new TreeSet<>(),frameFlags=new TreeSet<>(),jobFlags=new TreeSet<>();
    private final NativeBlockGeometry blocks=new NativeBlockGeometry(jobFlags);
    private BoundedSectionMeshCache cache;
    private ReplayMeshWriter sectionBuilder,actorScratch,actorOpaque,transparentScratch,sortedTransparent;
    private final ReplayMeshWriter.Mesh emptyMesh=new ReplayMeshWriter(ReplayMeshWriter.QUAD_BYTES).mesh();
    private RenderSceneLease lease;
    private RecordedBlockView view;
    private final ArrayDeque<SectionPos> queue=new ArrayDeque<>();
    private final Set<SectionPos> queued=new HashSet<>(),dirty=new HashSet<>(),capped=new HashSet<>(),blocked=new HashSet<>();
    private record SectionStats(long unknown,long air,long cells,long nativeQuads,long fluidQuads,long missing,List<String> flags){}
    private final Map<SectionPos,SectionStats> statistics=new HashMap<>();
    private SectionPos jobPos;
    private SceneSnapshot.Section jobRoot;
    private String jobContentKey;
    private int cellCursor,cellsBuiltLastFrame;
    private long jobUnknown,jobAir,jobNativeStart,jobFluidStart,jobMissingStart;
    private long meshGeneration=1,unknownCells,knownAirCells,builtCells,pendingCells,lastWorkNanos,maxWorkNanos;
    private String sceneHash="";
    private Stamp selectedStamp;
    private TrackRef viewpointTrack;
    private boolean closed,complete;
    private volatile boolean reservationReleased;
    private int actorBytes,transparentBytes;
    public ReplayWorldGeometry(ByteBudget sharedBudget,Map<UUID,NativeReplayActors.CachedSkin> skins)throws EprjException{this(sharedBudget,skins,Map.of(),Map.of());}
    public ReplayWorldGeometry(ByteBudget sharedBudget,Map<UUID,NativeReplayActors.CachedSkin> skins,
                               Map<ResourceKey<EquipmentAsset>,EquipmentClientInfo> armor,Map<String,Biome> biomes)throws EprjException{
        RenderSystem.assertOnRenderThread();if(armor.size()>256||biomes.size()>1024)throw new IllegalArgumentException("Selected resource caps");
        if(!ReplayViewportRenderer.canRetireScene())throw new IllegalStateException("Scene retirement busy; geometry admission deferred");
        reservation=Objects.requireNonNull(sharedBudget).reserve(MANAGED_ENVELOPE_BYTES);
        try{
            this.biomes=Map.copyOf(biomes);Map<ResourceKey<EquipmentAsset>,EquipmentClientInfo> selectedArmor=Map.copyOf(armor);
            actors=new NativeReplayActors(skins,selectedArmor::get);typed=new NativeTypedActors(actors,worldFlags);
            cache=new BoundedSectionMeshCache(ReplayViewportRenderer.TEXTURED_WORLD_BYTES,512);
            sectionBuilder=new ReplayMeshWriter(MAX_SECTION_BYTES);
            actorScratch=new ReplayMeshWriter(ReplayViewportRenderer.TEXTURED_DYNAMIC_BYTES);actorOpaque=new ReplayMeshWriter(ReplayViewportRenderer.TEXTURED_DYNAMIC_BYTES);
            transparentScratch=new ReplayMeshWriter(ReplayViewportRenderer.TEXTURED_DYNAMIC_BYTES);sortedTransparent=new ReplayMeshWriter(ReplayViewportRenderer.TEXTURED_DYNAMIC_BYTES);
        }catch(RuntimeException|Error failure){reservation.close();throw failure;}
    }
    /** On false caller still owns candidate. The predecessor retires behind GUI drain/fence. */
    public boolean trySetSceneLease(RenderSceneLease candidate){
        RenderSystem.assertOnRenderThread();Objects.requireNonNull(candidate);
        if(closed||candidate.closed())throw new IllegalStateException("Closed geometry/scene lease");
        if(candidate.before().entities().size()>256||candidate.before().sections().size()>512)throw new IllegalArgumentException("Recorded render scene caps");
        if(!ReplayViewportRenderer.canRetireScene())return false;
        RenderSceneLease previous=lease;lease=candidate;sceneHash=candidate.beforeHash();selectedStamp=candidate.selected();
        boolean reset=previous==null||previous.originX()!=candidate.originX()||previous.originY()!=candidate.originY()||previous.originZ()!=candidate.originZ()
            ||candidate.selected().compareTo(previous.selected())<0||previous.worldIdentity()==null||candidate.worldIdentity()==null
            ||!previous.worldIdentity().headerHash().equals(candidate.worldIdentity().headerHash());
        if(reset)resetWorld();
        else if(!previous.worldIdentity().hash().equals(candidate.worldIdentity().hash()))reconcile(previous);
        if(jobPos!=null){jobRoot=candidate.before().sections().get(jobPos);if(jobRoot==null)cancelJob();else view=new RecordedBlockView(candidate.before(),candidate.blocks(),biomes,jobFlags);}
        if(previous!=null)ReplayViewportRenderer.retireScene(previous);
        return true;
    }
    public void setSceneLease(RenderSceneLease candidate){if(!trySetSceneLease(candidate))throw new IllegalStateException("Scene retirement busy; caller retains candidate");}
    /** Same source clocks and lifetime/GAP/teleport guards as the actual actor draw. */
    public Optional<SpatialInterpolation.SpatialPose> spatialPose(TrackRef track){
        if(closed||lease==null||track==null)return Optional.empty();return RecordedActorInterpolation.pose(lease,track,selectedStamp,new HashSet<>());
    }
    /** Hides only this actor from our first-person body draw; never changes source state or world caches. */
    public void viewpointTrack(TrackRef track){RenderSystem.assertOnRenderThread();viewpointTrack=track;}
    private String contentKey(SectionPos pos){return lease.worldIdentity()==null?lease.beforeHash()+":"+pos:lease.worldIdentity().sections().get(pos);}
    private void resetWorld(){
        cache.clear();queue.clear();queued.clear();dirty.clear();capped.clear();blocked.clear();statistics.clear();cancelJob();meshGeneration++;
        worldFlags.clear();frameFlags.clear();
        var positions=new ArrayList<>(lease.before().sections().keySet());positions.sort(Comparator.comparingDouble(this::originDistance));for(var pos:positions)enqueue(pos);
        refreshMetrics();
    }
    private double originDistance(SectionPos p){double x=p.x()*16.0+8-lease.originX(),y=p.y()*16.0+8-lease.originY(),z=p.z()*16.0+8-lease.originZ();return x*x+y*y+z*z;}
    private void reconcile(RenderSceneLease previous){
        Set<SectionPos> changed=new HashSet<>();var old=previous.worldIdentity().sections();var next=lease.worldIdentity().sections();
        long used=cache.usedBytes();
        queue.removeIf(pos->!next.containsKey(pos));queued.retainAll(next.keySet());dirty.retainAll(next.keySet());capped.retainAll(next.keySet());blocked.retainAll(next.keySet());statistics.keySet().retainAll(next.keySet());
        for(var entry:old.entrySet())if(!Objects.equals(entry.getValue(),next.get(entry.getKey())))changed.add(entry.getKey());
        for(var entry:next.entrySet())if(!Objects.equals(entry.getValue(),old.get(entry.getKey())))changed.add(entry.getKey());
        for(var entry:cache.entries())if(!next.containsKey(entry.section())){cache.remove(entry.section());statistics.remove(entry.section());capped.remove(entry.section());blocked.remove(entry.section());dirty.remove(entry.section());}
        for(var pos:changed){
            var a=previous.before().sections().get(pos);var b=lease.before().sections().get(pos);
            if(a!=null&&b!=null&&(a.assignment().incarnationId()!=b.assignment().incarnationId()
                ||a.assignment().coverage()==Coverage.KNOWN&&b.assignment().coverage()==Coverage.UNKNOWN)){
                cache.remove(pos);statistics.remove(pos);
            }
        }
        // One full section halo covers diagonal fluid heights as well as six face neighbours.
        Set<SectionPos> affected=new HashSet<>();for(var p:changed)for(int y=-1;y<=1;y++)for(int z=-1;z<=1;z++)for(int x=-1;x<=1;x++){
            long px=(long)p.x()+x,py=(long)p.y()+y,pz=(long)p.z()+z;
            if(px<Integer.MIN_VALUE||px>Integer.MAX_VALUE||py<Integer.MIN_VALUE||py>Integer.MAX_VALUE||pz<Integer.MIN_VALUE||pz>Integer.MAX_VALUE)continue;
            var neighbor=new SectionPos((int)px,(int)py,(int)pz);if(next.containsKey(neighbor))affected.add(neighbor);
        }
        if(cache.usedBytes()<used){affected.addAll(blocked);blocked.clear();}
        if(jobPos!=null&&affected.contains(jobPos))cancelJob();
        var ordered=new ArrayList<>(affected);ordered.sort(Comparator.comparingDouble(this::originDistance));for(var pos:ordered){capped.remove(pos);blocked.remove(pos);enqueue(pos);}
    }
    private void enqueue(SectionPos pos){if(!lease.before().sections().containsKey(pos))return;dirty.add(pos);if(queued.add(pos))queue.addLast(pos);}
    private void cancelJob(){jobPos=null;jobRoot=null;view=null;jobContentKey=null;cellCursor=0;if(sectionBuilder!=null)sectionBuilder.begin();jobFlags.clear();}
    private boolean startJob(){
        while(!queue.isEmpty()){
            SectionPos pos=queue.removeFirst();queued.remove(pos);var root=lease.before().sections().get(pos);
            if(root==null||!dirty.contains(pos)){dirty.remove(pos);continue;}
            jobPos=pos;jobRoot=root;jobContentKey=contentKey(pos);cellCursor=0;jobUnknown=jobAir=0;
            sectionBuilder.begin();jobFlags.clear();jobNativeStart=blocks.nativeQuads;jobFluidStart=blocks.fluidQuads;jobMissingStart=blocks.missingBlocks;
            view=new RecordedBlockView(lease.before(),lease.blocks(),biomes,jobFlags);return true;
        }
        return false;
    }
    private void commitJob(boolean truncated){
        var mesh=sectionBuilder.mesh();SectionPos pos=jobPos;
        if(cache.put(pos,jobContentKey,mesh)){
            statistics.put(pos,new SectionStats(jobUnknown,jobAir,cellCursor,blocks.nativeQuads-jobNativeStart,blocks.fluidQuads-jobFluidStart,blocks.missingBlocks-jobMissingStart,List.copyOf(jobFlags)));
            if(truncated)capped.add(pos);else capped.remove(pos);blocked.remove(pos);
        }else blocked.add(pos);
        dirty.remove(pos);cancelJob();
    }
    private void advanceWorld(long deadline){
        cellsBuiltLastFrame=0;int workUnits=0;
        while(cellsBuiltLastFrame<MAX_CELLS_PER_FRAME&&(workUnits==0||System.nanoTime()<deadline)){
            workUnits++;
            if(jobPos==null&&!startJob())break;
            var page=jobRoot.sourcePage();
            if(cellCursor==0&&!jobRoot.dirty()&&(page.knownMode()==KnownMaskMode.EMPTY||page.palette().size()==1&&page.palette().getFirst()==1)){
                if(page.knownMode()==KnownMaskMode.EMPTY){jobUnknown=4096;jobFlags.add("PARTIAL_COVERAGE_UNKNOWN_IS_NOT_AIR");}else jobAir=4096;
                cellCursor=4096;commitJob(false);continue;
            }
            int index=cellCursor++,id=jobRoot.cells().stateAt(index);cellsBuiltLastFrame++;
            if(id==0){jobUnknown++;jobFlags.add("PARTIAL_COVERAGE_UNKNOWN_IS_NOT_AIR");}else if(id==1)jobAir++;
            else{
                long x=(long)jobPos.x()*16+(index&15),y=(long)jobPos.y()*16+(index>>>8),z=(long)jobPos.z()*16+(index>>>4&15);
                if(Math.abs(x)>30_000_000||Math.abs(z)>30_000_000||Math.abs(y)>1_000_000)jobFlags.add("BOUNDS_DEGRADED");
                else blocks.cell(view,new BlockPos((int)x,(int)y,(int)z),lease.originX(),lease.originY(),lease.originZ(),sectionBuilder,sectionBuilder);
            }
            if(sectionBuilder.truncated()){jobFlags.add("SECTION_MESH_CAP_PARTIAL");commitJob(true);}
            else if(cellCursor==4096)commitJob(false);
        }
        refreshMetrics();
    }
    private void refreshMetrics(){
        unknownCells=knownAirCells=builtCells=0;worldFlags.clear();worldFlags.add("APPROXIMATE_AMBIENT_OCCLUSION");
        for(var stats:statistics.values()){unknownCells+=stats.unknown();knownAirCells+=stats.air();builtCells+=stats.cells();worldFlags.addAll(stats.flags());}
        if(!blocked.isEmpty())worldFlags.add("WORLD_MESH_POOL_CAP_PARTIAL");if(!capped.isEmpty())worldFlags.add("SECTION_MESH_CAP_PARTIAL");
        if(lease!=null&&lease.worldIdentity()==null)worldFlags.add("WORLD_CONTENT_IDENTITY_MISSING");
        if(lease!=null&&!lease.before().gaps().isEmpty())worldFlags.add("GAP_IN_HISTORY");
        pendingCells=(long)dirty.size()*4096-(jobPos==null?0:cellCursor);complete=dirty.isEmpty()&&jobPos==null&&blocked.isEmpty()&&capped.isEmpty();
    }
    @Override public ReplayViewportRenderer.TexturedFrame frame(long timeUs,ReplayCamera.Snapshot camera){
        RenderSystem.assertOnRenderThread();if(closed||lease==null)throw new IllegalStateException("No owned scene");if(timeUs<lease.before().stamp().timeUs())throw new IllegalArgumentException("Selected time before discrete state");
        long start=System.nanoTime(),deadline=start+COOPERATIVE_NANOS;advanceWorld(start+250_000);frameFlags.clear();
        if(!dirty.isEmpty()||jobPos!=null)frameFlags.add("WORLD_MESH_LOADING");frameFlags.addAll(jobFlags);
        var poses=new HashMap<TrackRef,SpatialInterpolation.SpatialPose>();Stamp selected=new Stamp(timeUs,timeUs==lease.selected().timeUs()?lease.selected().eventSeq():Long.MAX_VALUE,lease.selected().clientTickSeq());selectedStamp=selected;
        for(TrackRef track:lease.before().entities().keySet())RecordedActorInterpolation.pose(lease,track,selected,frameFlags).ifPresent(pose->poses.put(track,pose));
        actorScratch.begin();var animationFrames=ReplayActorAnimation.frames(lease,selected,frameFlags);
        SceneSnapshot actorScene=lease.before();
        if(viewpointTrack!=null&&actorScene.entities().containsKey(viewpointTrack)){
            var visible=new HashMap<>(actorScene.entities());visible.remove(viewpointTrack);
            actorScene=new SceneSnapshot(actorScene.stamp(),actorScene.epoch(),actorScene.roundId(),actorScene.sections(),visible,actorScene.boundaries(),actorScene.visuals(),actorScene.gaps(),actorScene.estimatedManagedBytes());
        }
        actors.render(actorScene,lease.types(),lease.equipment(),poses,lease.originX(),lease.originY(),lease.originZ(),timeUs,actorScratch,frameFlags,deadline,animationFrames);
        typed.render(lease,poses,timeUs,camera,actorScratch,frameFlags,deadline);var actorMesh=actorScratch.mesh();actorOpaque.begin();transparentScratch.begin();sortedTransparent.begin();
        if(actorMesh.ranges().stream().anyMatch(r->r.material().foil()!=ReplayMaterial.Foil.NONE))frameFlags.add("APPROXIMATE_GLINT_MATERIAL");
        actorOpaque.append(filtered(actorMesh,false));
        var entries=new ArrayList<>(cache.entries());entries.sort(Comparator.comparingDouble(entry->{var p=entry.section();double x=p.x()*16.0+8-lease.originX()-camera.x(),y=p.y()*16.0+8-lease.originY()-camera.y(),z=p.z()*16.0+8-lease.originZ()-camera.z();return x*x+y*y+z*z;}));
        List<ReplayViewportRenderer.StaticChunk> chunks=new ArrayList<>();for(var entry:entries){if(entry.mesh().bytes()>0)chunks.add(new ReplayViewportRenderer.StaticChunk(entry.id(),entry.revision(),entry.gpuOffset(),entry.mesh()));transparentScratch.append(filtered(entry.mesh(),true));}
        transparentScratch.append(filtered(actorMesh,true));sortedTransparent.appendSorted(transparentScratch.mesh(),camera.x(),camera.y(),camera.z());
        if(actorScratch.truncated()||actorOpaque.truncated())frameFlags.add("ACTOR_MESH_CAP_PARTIAL");if(transparentScratch.truncated()||sortedTransparent.truncated())frameFlags.add("TRANSLUCENT_MESH_CAP_PARTIAL");
        actorBytes=actorOpaque.bytes();transparentBytes=sortedTransparent.bytes();lastWorkNanos=System.nanoTime()-start;maxWorkNanos=Math.max(maxWorkNanos,lastWorkNanos);if(lastWorkNanos>COOPERATIVE_NANOS)frameFlags.add("COOPERATIVE_NATIVE_CALL_OVERRUN");
        return new ReplayViewportRenderer.TexturedFrame(meshGeneration,emptyMesh,actorOpaque.mesh(),sortedTransparent.mesh(),chunks);
    }
    private static ReplayMeshWriter.Mesh filtered(ReplayMeshWriter.Mesh mesh,boolean transparent){return new ReplayMeshWriter.Mesh(mesh.vertices(),mesh.vertexCount(),mesh.ranges().stream().filter(r->r.material().translucent()==transparent).toList(),mesh.truncated(),mesh.droppedQuads());}
    @Override public String sceneHash(long timeUs){return sceneHash;}
    @Override public void materialFallback(String reason){frameFlags.add(reason);}
    @Override public List<String> fidelity(){TreeSet<String> flags=new TreeSet<>(worldFlags);flags.addAll(frameFlags);return List.copyOf(flags);}
    public record Diagnostics(String sceneHash,long meshGeneration,long nativeBlockQuads,long nativeFluidQuads,long missingBlocks,long unknownCells,long knownAirCells,long builtCells,long pendingCells,int cellsBuiltLastFrame,long workNanosLastFrame,long maxWorkNanos,int worldBytes,int actorBytes,int translucentBytes,boolean worldComplete,boolean closed,long managedEnvelopeBytes,NativeReplayActors.Diagnostics actors,List<String> fidelity,int cachedSections,int queuedSections,int sectionCellCursor){}
    public Diagnostics diagnostics(){long nativeQuads=0,fluid=0,missing=0;for(var stats:statistics.values()){nativeQuads+=stats.nativeQuads();fluid+=stats.fluidQuads();missing+=stats.missing();}return new Diagnostics(sceneHash,meshGeneration,nativeQuads,fluid,missing,unknownCells,knownAirCells,builtCells,pendingCells,cellsBuiltLastFrame,lastWorkNanos,maxWorkNanos,cache==null?0:(int)cache.usedBytes(),actorBytes,transparentBytes,complete,closed,reservationReleased?0:MANAGED_ENVELOPE_BYTES,actors.diagnostics(),fidelity(),cache==null?0:cache.size(),queue.size(),cellCursor);}
    public record MeshEvidence(long meshGeneration,String sceneHash,int firstQuad,int quadCount,Bytes packedBlockVertices,List<ReplayMeshWriter.Range> materials,boolean worldComplete){public MeshEvidence{materials=List.copyOf(materials);}}
    /** Actual committed cache bytes only, at most96KiB/call; resource models are never re-read. */
    public MeshEvidence worldMeshEvidence(int firstQuad,int quadCount){
        RenderSystem.assertOnRenderThread();if(closed||firstQuad<0||quadCount<0||quadCount>512)throw new IllegalArgumentException("Evidence copy cap512 quads");
        var entries=cache.entries();int total=0;for(var entry:entries)total+=entry.mesh().vertexCount()/6;if(firstQuad>total)throw new IllegalArgumentException("Evidence offset");
        int count=Math.min(quadCount,total-firstQuad),skip=firstQuad,left=count,vertices=0;ByteBuffer output=ByteBuffer.allocate(count*ReplayMeshWriter.QUAD_BYTES);List<ReplayMeshWriter.Range> materials=new ArrayList<>();
        for(var entry:entries){
            var mesh=entry.mesh();int quads=mesh.vertexCount()/6;if(skip>=quads){skip-=quads;continue;}int take=Math.min(left,quads-skip),first=skip*6,last=first+take*6;
            var input=mesh.vertices().duplicate();input.position(first*ReplayMeshWriter.VERTEX_BYTES);input.limit(last*ReplayMeshWriter.VERTEX_BYTES);output.put(input);
            for(var range:mesh.ranges()){int from=Math.max(first,range.firstVertex()),to=Math.min(last,range.firstVertex()+range.vertexCount());if(to>from)materials.add(new ReplayMeshWriter.Range(vertices+from-first,to-from,range.material()));}
            vertices+=take*6;left-=take;skip=0;if(left==0)break;
        }
        return new MeshEvidence(meshGeneration,sceneHash,firstQuad,count,new Bytes(output.array()),materials,complete);
    }
    @Override public void close(){
        RenderSystem.assertOnRenderThread();if(closed)return;RenderSceneLease previous=lease;
        ReplayViewportRenderer.retireSceneOnClose(()->{try{if(previous!=null)previous.close();}finally{reservation.close();reservationReleased=true;}});
        closed=true;lease=null;view=null;jobRoot=null;queue.clear();queued.clear();dirty.clear();statistics.clear();cache.clear();cache=null;
        sectionBuilder=actorScratch=actorOpaque=transparentScratch=sortedTransparent=null;actors.close();typed.close();
    }
}

