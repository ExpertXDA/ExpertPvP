package dev.expertpvp.replay.p0;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.opengl.GlTexture;
import com.mojang.blaze3d.pipeline.BlendFunction;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.DepthTestFunction;
import com.mojang.blaze3d.shaders.UniformType;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.textures.GpuSampler;
import com.mojang.blaze3d.textures.TextureFormat;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import dev.expertpvp.mixin.GuiGraphicsAccessor;
import dev.expertpvp.mixin.RenderPipelinesAccessor;
import dev.expertpvp.replay.render.ReplayMaterial;
import dev.expertpvp.replay.render.ReplayMeshWriter;
import dev.expertpvp.replay.render.ReplayResourceRetirement;
import dev.expertpvp.replay.render.PreparedMaterialBindings;
import dev.expertpvp.replay.render.ReplayAtlasSnapshotPolicy;
import dev.expertpvp.replay.render.resources.ReplayReloadObserver;
import dev.expertpvp.replay.render.resources.ReplayCachedSkinResources;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.gui.render.state.BlitRenderState;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.entity.ItemRenderer;
import net.minecraft.data.AtlasIds;
import net.minecraft.resources.Identifier;
import org.joml.Matrix3x2f;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL43C;
import org.lwjgl.system.MemoryUtil;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.List;
import java.util.OptionalDouble;
import java.util.OptionalInt;

/**
 * Renders replay geometry into a separate color and depth target.
 * The renderer owns its uniforms and uses the camera supplied by the replay screen.
 */
public final class ReplayViewportRenderer implements AutoCloseable {
    private static final org.slf4j.Logger LOGGER=com.mojang.logging.LogUtils.getLogger();
    public static final long MAX_OWNED_GPU_BYTES=96L*1024*1024;
    public static final long MAX_OWNED_NATIVE_STAGING_BYTES=16L*1024*1024;
    public static final int MAX_MESH_BYTES=256*1024, VERTEX_BYTES=20;
    /** Owned position/color/normal triangles, written into the caller-owned bounded staging buffer. */
    public record MeshData(ByteBuffer vertices,int vertexCount){
        public MeshData{
            if(vertices==null||vertexCount<0||vertexCount>MAX_MESH_BYTES/VERTEX_BYTES||vertexCount%3!=0
                ||vertices.remaining()!=vertexCount*VERTEX_BYTES)throw new IllegalArgumentException("Invalid owned viewport mesh");
        }
        public int bytes(){return vertices.remaining();}
    }
    /** Resource calls happen on the render thread; providers must not read or change a live world. */
    public interface GeometryProvider extends AutoCloseable {
        MeshData section(ByteBuffer staging);
        MeshData actors(long timeUs,ReplayCamera.Snapshot camera,ByteBuffer staging);
        MeshData translucent(long timeUs,ReplayCamera.Snapshot camera,ByteBuffer staging);
        String sceneHash(long timeUs);
        List<String> fidelity();
        @Override default void close(){ }
    }
    /** Textured scene data supplied by the replay player. */
    public interface TexturedGeometryProvider extends GeometryProvider {
        TexturedFrame frame(long timeUs,ReplayCamera.Snapshot camera);
        void materialFallback(String reason);
        private static MeshData empty(ByteBuffer staging){ByteBuffer b=staging.duplicate();b.clear();b.limit(0);return new MeshData(b,0);}
        @Override default MeshData section(ByteBuffer staging){return empty(staging);}
        @Override default MeshData actors(long timeUs,ReplayCamera.Snapshot camera,ByteBuffer staging){return empty(staging);}
        @Override default MeshData translucent(long timeUs,ReplayCamera.Snapshot camera,ByteBuffer staging){return empty(staging);}
    }
    public record StaticChunk(long meshId,long revision,int gpuOffset,ReplayMeshWriter.Mesh mesh){
        public StaticChunk{
            if(meshId<1||revision<1||gpuOffset<0||gpuOffset%ReplayMeshWriter.QUAD_BYTES!=0||mesh.bytes()>512*1024||(long)gpuOffset+mesh.bytes()>TEXTURED_WORLD_BYTES)
                throw new IllegalArgumentException("Static mesh pool chunk");
        }
    }
    public record TexturedFrame(long meshGeneration,ReplayMeshWriter.Mesh world,ReplayMeshWriter.Mesh actors,ReplayMeshWriter.Mesh translucent,List<StaticChunk> staticChunks){
        public TexturedFrame(long meshGeneration,ReplayMeshWriter.Mesh world,ReplayMeshWriter.Mesh actors,ReplayMeshWriter.Mesh translucent){this(meshGeneration,world,actors,translucent,List.of());}
        public TexturedFrame{
            if(world.bytes()>TEXTURED_WORLD_BYTES||actors.bytes()>TEXTURED_DYNAMIC_BYTES||translucent.bytes()>TEXTURED_DYNAMIC_BYTES)throw new IllegalArgumentException("Textured frame caps");
            staticChunks=List.copyOf(staticChunks);if(staticChunks.size()>512)throw new IllegalArgumentException("Static chunk cap512");
        }
    }
    public static final int TEXTURED_WORLD_BYTES=8*1024*1024,TEXTURED_DYNAMIC_BYTES=256*1024,TEXTURED_STAGING_BYTES=1024*1024;
    private static final int STATIC_UPLOAD_BYTES=(512*1024/ReplayMeshWriter.QUAD_BYTES)*ReplayMeshWriter.QUAD_BYTES;
    private static final class SyntheticGeometry implements GeometryProvider {
        private static MeshData data(ReplayMeshBuilder.Mesh mesh){return new MeshData(mesh.vertices(),mesh.vertexCount());}
        public MeshData section(ByteBuffer staging){return data(ReplayMeshBuilder.section().build(null,staging));}
        public MeshData actors(long timeUs,ReplayCamera.Snapshot camera,ByteBuffer staging){return data(ReplayMeshBuilder.actors(SyntheticReplayScene.at(timeUs)).build(null,staging));}
        public MeshData translucent(long timeUs,ReplayCamera.Snapshot camera,ByteBuffer staging){return data(ReplayMeshBuilder.translucent().build(camera,staging));}
        public String sceneHash(long timeUs){return SyntheticReplayScene.at(timeUs).canonicalHash();}
        public List<String> fidelity(){return SyntheticReplayScene.FIDELITY;}
    }
    private static final int MAX_RETIREMENTS=8;
    private static final int UNIFORM_BYTES=96;
    private static final ArrayDeque<Retirement> WAITING_FOR_GUI_DRAIN=new ArrayDeque<>();
    private static final ArrayDeque<Retirement> FAILED_RESOURCE_RELEASE=new ArrayDeque<>();
    private static final ArrayDeque<ReplayResourceRetirement> WAITING_SCENE_RELEASE=new ArrayDeque<>(),FAILED_SCENE_RELEASE=new ArrayDeque<>();
    private static int sceneReleaseCount;
    private static long allOwnedGpuBytes;
    private static long allOwnedNativeStagingBytes;
    private static int retirementCount;
    private static RenderPipeline pipeline(boolean translucent){
        var builder=RenderPipeline.builder()
            .withLocation(Identifier.fromNamespaceAndPath("expertpvp","replay/p0/"+(translucent?"translucent":"opaque")))
            .withVertexShader(Identifier.fromNamespaceAndPath("expertpvp","replay/p0_scene"))
            .withFragmentShader(Identifier.fromNamespaceAndPath("expertpvp","replay/p0_scene"))
            .withUniform("ReplayView",UniformType.UNIFORM_BUFFER)
            .withVertexFormat(DefaultVertexFormat.POSITION_COLOR_NORMAL,VertexFormat.Mode.TRIANGLES)
            .withDepthTestFunction(DepthTestFunction.LESS_DEPTH_TEST).withDepthWrite(!translucent).withCull(false);
        if(translucent)builder.withBlend(BlendFunction.TRANSLUCENT);else builder.withoutBlend();
        return RenderPipelinesAccessor.expertpvp$register(builder.build());
    }
    private static final RenderPipeline OPAQUE=pipeline(false),TRANSLUCENT=pipeline(true);
    private static final String ITEM_FOIL=ItemRenderer.ENCHANTED_GLINT_ITEM.toString();
    private static final String ARMOR_FOIL=ItemRenderer.ENCHANTED_GLINT_ARMOR.toString();
    private static RenderPipeline texturedPipeline(ReplayMaterial.Layer layer,boolean foil){
        String path="replay/native/"+layer.name().toLowerCase(java.util.Locale.ROOT)+(foil?"_foil":"");
        var b=RenderPipeline.builder().withLocation(Identifier.fromNamespaceAndPath("expertpvp",path))
            .withVertexShader(Identifier.fromNamespaceAndPath("expertpvp","replay/textured_scene"))
            .withFragmentShader(Identifier.fromNamespaceAndPath("expertpvp","replay/textured_scene"))
            .withUniform("ReplayView",UniformType.UNIFORM_BUFFER).withSampler("ReplayTexture")
            .withVertexFormat(DefaultVertexFormat.BLOCK,VertexFormat.Mode.TRIANGLES)
            .withDepthTestFunction(DepthTestFunction.LEQUAL_DEPTH_TEST).withDepthWrite(layer==ReplayMaterial.Layer.OPAQUE||layer==ReplayMaterial.Layer.CUTOUT).withCull(false);
        if(layer==ReplayMaterial.Layer.CUTOUT)b.withShaderDefine("REPLAY_CUTOUT");
        if(foil)b.withSampler("ReplayFoil").withShaderDefine("REPLAY_GLINT");
        if(layer==ReplayMaterial.Layer.OPAQUE||layer==ReplayMaterial.Layer.CUTOUT)b.withoutBlend();else b.withBlend(BlendFunction.TRANSLUCENT);
        return RenderPipelinesAccessor.expertpvp$register(b.build());
    }
    private static RenderPipeline[] texturedPipelines(boolean foil){
        return java.util.Arrays.stream(ReplayMaterial.Layer.values()).map(layer->texturedPipeline(layer,foil)).toArray(RenderPipeline[]::new);
    }
    private static final RenderPipeline[] TEXTURED_PIPELINES=texturedPipelines(false),FOIL_PIPELINES=texturedPipelines(true);
    private static final class OwnedTarget extends RenderTarget {
        OwnedTarget(){super("ExpertReplay viewport",true);}
        void retirementHandles(List<ReplayResourceRetirement.Handle> handles){
            if(depthTextureView!=null){var resource=depthTextureView;handles.add(new ReplayResourceRetirement.Handle("depth-view",resource::close));}
            if(colorTextureView!=null){var resource=colorTextureView;handles.add(new ReplayResourceRetirement.Handle("color-view",resource::close));}
            if(depthTexture!=null){var resource=depthTexture;handles.add(new ReplayResourceRetirement.Handle("depth-texture",resource::close));}
            if(colorTexture!=null){var resource=colorTexture;handles.add(new ReplayResourceRetirement.Handle("color-texture",resource::close));}
        }
    }
    private static final class Resources {
        OwnedTarget target;
        GpuBuffer section,actors,transparent,uniform;
        ByteBuffer staging,uniformStaging;
        long bytes,nativeBytes;
        int sectionVertices;
        int staticUploadedBytes;
        final java.util.Map<Long,Long> staticVersions=new java.util.HashMap<>();
        long meshGeneration;
        ReplayResourceRetirement retirement;
        final java.util.Map<String,AtlasCopy> atlasCopies=new java.util.LinkedHashMap<>();
        boolean injectCloseFailure;
        boolean destroy(){
            if(retirement==null){
                List<ReplayResourceRetirement.Handle> handles=new java.util.ArrayList<>();if(target!=null)target.retirementHandles(handles);
                if(section!=null)handles.add(new ReplayResourceRetirement.Handle("section-buffer",section::close));
                if(actors!=null)handles.add(new ReplayResourceRetirement.Handle("actor-buffer",actors::close));
                if(transparent!=null)handles.add(new ReplayResourceRetirement.Handle("transparent-buffer",transparent::close));
                if(uniform!=null)handles.add(new ReplayResourceRetirement.Handle("uniform-buffer",uniform::close));
                if(staging!=null)handles.add(new ReplayResourceRetirement.Handle("mesh-staging",()->MemoryUtil.memFree(staging)));
                if(uniformStaging!=null)handles.add(new ReplayResourceRetirement.Handle("uniform-staging",()->MemoryUtil.memFree(uniformStaging)));
                for(var entry:atlasCopies.entrySet()){
                    var copy=entry.getValue();
                    if(copy.view!=null)handles.add(new ReplayResourceRetirement.Handle(entry.getKey()+"-view",copy.view::close));
                    if(copy.texture!=null)handles.add(new ReplayResourceRetirement.Handle(entry.getKey()+"-texture",copy.texture::close));
                }
                if(injectCloseFailure&&!handles.isEmpty()){
                    var first=handles.getFirst();handles.set(0,new ReplayResourceRetirement.Handle(first.name(),()->{
                        if(injectCloseFailure){injectCloseFailure=false;throw new IllegalStateException("Injected own resource close failure before native close");}
                        first.release().close();
                    }));
                }
                retirement=new ReplayResourceRetirement(handles);
            }
            return retirement.attempt();
        }
    }
    private static final class AtlasCopy {
        GpuTexture texture;GpuTextureView view;GpuSampler sampler;
        AtlasSnapshot evidence;
    }
    public record AtlasSnapshot(String textureKey,int width,int height,int sourceMipLevels,int copiedMipLevels,
                                String format,long bytes,long resourceGeneration,int sourceIdentity,int snapshotIdentity){}
    private static final class AtlasAdmissionDeferred extends RuntimeException {
        AtlasAdmissionDeferred(){super("GPU retirement/budget busy; native atlas snapshot deferred");}
    }
    private record Retirement(ReplayViewportRenderer owner,Resources resources){}
    public record Diagnostics(long generation,long frames,long submissions,long ownedGpuBytes,long activeGpuBytes,
                              long retiredGpuBytes,long allOwnedGpuBytes,int pendingRetirements,boolean closed,
                              boolean resourcesFreed,String lastError,long timeUs,String sceneHash,
                              float cameraX,float cameraY,float cameraZ,float cameraYaw,float cameraPitch,
                              int width,int height,int vertexCount,long managedNativeStagingBytes,List<String> fidelity,
                              int uploadedBytesLastFrame,long texturedDrawCalls,int staticUploadedBytes,int pendingSceneReleases,long allManagedNativeStagingBytes,
                              int failedResourceRetirements,int failedSceneRetirements,long retirementFailures,int pendingStaticUploads,
                              long activeAtlasSnapshotBytes,List<AtlasSnapshot> atlasSnapshots){
        public Diagnostics{fidelity=List.copyOf(fidelity);atlasSnapshots=List.copyOf(atlasSnapshots);}
    }
    private Resources resources;
    // Kept independently from the resized FBO/mesh buffers: one phase snapshot per viewer lifetime.
    private Resources atlasResources;
    private List<AtlasSnapshot> atlasEvidence=List.of();
    private final GeometryProvider geometry;
    private final long resourceGeneration=ReplayReloadObserver.generation();
    private long generation=1,frames,submissions,retiredBytes,retiredNativeBytes,timeUs;
    private String lastError="",sceneHash="",materialKey="",renderStage="";
    private int vertexCount,lastWidth,lastHeight,uploadedBytesLastFrame,pendingStaticUploads;
    private long texturedDrawCalls;
    private long retirementFailures;
    private boolean closed,failNextDraw,closeDuringNextDraw,failNextResourceClose;
    private ReplayCamera.Snapshot camera=new ReplayCamera().snapshot();
    public ReplayViewportRenderer(){this(new SyntheticGeometry());}
    public ReplayViewportRenderer(GeometryProvider geometry){this.geometry=java.util.Objects.requireNonNull(geometry);}
    public RenderTarget ownTarget(){return resources==null?null:resources.target;}
    /** Exposes the owned texture for measurement. Callers must leave it open. */
    public GpuTexture ownAtlasSnapshotTexture(String textureKey){
        RenderSystem.assertOnRenderThread();var copy=atlasResources==null?null:atlasResources.atlasCopies.get(textureKey);return copy==null?null:copy.texture;
    }
    public long generation(){return generation;}
    public void invalidateScene(){if(!closed)generation++;}
    public void injectNextDrawFailure(){failNextDraw=true;}
    public void injectCloseDuringNextDraw(){closeDuringNextDraw=true;}
    public void injectNextResourceCloseFailureForTest(){failNextResourceClose=true;}
    public Diagnostics diagnosticSnapshot(){
        long atlasBytes=atlasResources==null?0:atlasResources.bytes;
        long active=(resources==null?0:resources.bytes)+atlasBytes;
        return new Diagnostics(generation,frames,submissions,active+retiredBytes,active,retiredBytes,allOwnedGpuBytes,
            retirementCount,closed,resources==null&&atlasResources==null&&retiredBytes==0,lastError,timeUs,sceneHash,
            camera.x(),camera.y(),camera.z(),camera.yaw(),camera.pitch(),lastWidth,lastHeight,vertexCount,
            (resources==null?0:resources.nativeBytes)+retiredNativeBytes,geometry.fidelity(),uploadedBytesLastFrame,texturedDrawCalls,
            resources==null?0:resources.staticUploadedBytes,sceneReleaseCount,allOwnedNativeStagingBytes,FAILED_RESOURCE_RELEASE.size(),FAILED_SCENE_RELEASE.size(),retirementFailures,pendingStaticUploads,atlasBytes,atlasEvidence);
    }
    private boolean allocate(int width,int height){
        if(resources!=null&&resources.target.width==width&&resources.target.height==height)return true;
        retire();
        boolean textured=geometry instanceof TexturedGeometryProvider;
        long estimate=(long)width*height*8+(textured?TEXTURED_WORLD_BYTES+2L*TEXTURED_DYNAMIC_BYTES:3L*ReplayMeshBuilder.MAX_BYTES)+UNIFORM_BYTES;
        long nativeEstimate=(textured?TEXTURED_STAGING_BYTES:ReplayMeshBuilder.MAX_BYTES)+UNIFORM_BYTES;
        if(retirementCount>=MAX_RETIREMENTS||estimate>MAX_OWNED_GPU_BYTES-allOwnedGpuBytes||nativeEstimate>MAX_OWNED_NATIVE_STAGING_BYTES-allOwnedNativeStagingBytes){
            lastError="GPU retirement busy; viewport allocation deferred";return false;
        }
        Resources next=new Resources();next.bytes=estimate;next.nativeBytes=nativeEstimate;
        allOwnedGpuBytes+=estimate;allOwnedNativeStagingBytes+=nativeEstimate;
        try{
            next.target=new OwnedTarget();next.target.createBuffers(width,height);
            var device=RenderSystem.getDevice();
            next.staging=MemoryUtil.memAlloc(textured?TEXTURED_STAGING_BYTES:ReplayMeshBuilder.MAX_BYTES);
            next.uniformStaging=MemoryUtil.memAlloc(UNIFORM_BYTES);
            next.nativeBytes=next.staging.capacity()+UNIFORM_BYTES;
            next.section=device.createBuffer(()->"ExpertReplay owned section",GpuBuffer.USAGE_VERTEX|GpuBuffer.USAGE_COPY_DST,textured?TEXTURED_WORLD_BYTES:MAX_MESH_BYTES);
            if(!textured){var mesh=geometry.section(next.staging);if(mesh.bytes()>0)device.createCommandEncoder().writeToBuffer(next.section.slice(0,mesh.bytes()),mesh.vertices());next.sectionVertices=mesh.vertexCount();}
            next.actors=device.createBuffer(()->"ExpertReplay owned actor vertices",GpuBuffer.USAGE_VERTEX|GpuBuffer.USAGE_COPY_DST,textured?TEXTURED_DYNAMIC_BYTES:ReplayMeshBuilder.MAX_BYTES);
            next.transparent=device.createBuffer(()->"ExpertReplay owned transparent vertices",GpuBuffer.USAGE_VERTEX|GpuBuffer.USAGE_COPY_DST,textured?TEXTURED_DYNAMIC_BYTES:ReplayMeshBuilder.MAX_BYTES);
            next.uniform=device.createBuffer(()->"ExpertReplay view uniforms",GpuBuffer.USAGE_UNIFORM|GpuBuffer.USAGE_COPY_DST,UNIFORM_BYTES);
            next.bytes=(long)width*height*8+next.section.size()+next.actors.size()+next.transparent.size()+next.uniform.size();
            allOwnedGpuBytes+=next.bytes-estimate;allOwnedNativeStagingBytes+=next.nativeBytes-nativeEstimate;resources=next;generation++;next.meshGeneration=generation;lastError="";lastWidth=width;lastHeight=height;
            return true;
        }catch(RuntimeException|Error ex){retireResources(next);throw ex;}
    }
    /** Render directly to owned attachments, then enqueue only an immutable GUI texture sample. */
    public boolean render(GuiGraphics gui,int x,int y,int width,int height,int pixelWidth,int pixelHeight,
                          long selectedTimeUs,ReplayCamera replayCamera){
        RenderSystem.assertOnRenderThread();if(closed||width<1||height<1)return false;
        if(resourceGeneration!=ReplayReloadObserver.generation()){lastError="RESOURCE_GENERATION_CHANGED";close();return false;}
        camera=replayCamera.snapshot();timeUs=selectedTimeUs;
        try{
            materialKey="";renderStage="viewport-allocation";
            int w=Math.clamp(pixelWidth,1,1920),h=Math.clamp(pixelHeight,1,1080);
            if(!allocate(w,h))return false;
            final Resources owned=resources;long drawGeneration=generation;
            sceneHash=geometry.sceneHash(selectedTimeUs);
            if(geometry instanceof TexturedGeometryProvider textured)return renderTextured(gui,x,y,width,height,w,h,selectedTimeUs,replayCamera,owned,drawGeneration,textured);
            var encoder=RenderSystem.getDevice().createCommandEncoder();
            if(owned.meshGeneration!=generation){
                var section=geometry.section(owned.staging);
                if(section.bytes()>0)encoder.writeToBuffer(owned.section.slice(0,section.bytes()),section.vertices());
                owned.sectionVertices=section.vertexCount();owned.meshGeneration=generation;
            }
            var actors=geometry.actors(selectedTimeUs,camera,owned.staging);
            if(actors.bytes()>0)encoder.writeToBuffer(owned.actors.slice(0,actors.bytes()),actors.vertices());
            int actorVertices=actors.vertexCount();
            var transparent=geometry.translucent(selectedTimeUs,camera,owned.staging);
            if(transparent.bytes()>0)encoder.writeToBuffer(owned.transparent.slice(0,transparent.bytes()),transparent.vertices());
            int transparentVertices=transparent.vertexCount();
            ByteBuffer uniforms=owned.uniformStaging;uniforms.clear();
            replayCamera.viewProjection(w/(float)h).get(0,uniforms);
            uniforms.position(64);uniforms.putFloat(-3.5f).putFloat(1.8f).putFloat(3.1f).putFloat(1);
            uniforms.putFloat(camera.x()).putFloat(camera.y()).putFloat(camera.z()).putFloat(1);uniforms.flip();
            encoder.writeToBuffer(owned.uniform.slice(),uniforms);
            try(RenderPass pass=encoder.createRenderPass(()->"ExpertReplay synthetic scene",owned.target.getColorTextureView(),
                OptionalInt.of(0xFF132336),owned.target.getDepthTextureView(),OptionalDouble.of(1))){
                pass.setPipeline(OPAQUE);pass.setUniform("ReplayView",owned.uniform);
                if(failNextDraw){failNextDraw=false;throw new IllegalStateException("Injected replay draw failure");}
                if(closeDuringNextDraw){closeDuringNextDraw=false;close();}
                if(closed||generation!=drawGeneration||resourceGeneration!=ReplayReloadObserver.generation()){if(!closed)close();return false;}
                draw(pass,owned.section,owned.sectionVertices);
                draw(pass,owned.actors,actorVertices);
                pass.setPipeline(TRANSLUCENT);pass.setUniform("ReplayView",owned.uniform);
                draw(pass,owned.transparent,transparentVertices);
            }
            if(closed||generation!=drawGeneration||resourceGeneration!=ReplayReloadObserver.generation()){if(!closed)close();return false;}
            vertexCount=owned.sectionVertices+actorVertices+transparentVertices;frames++;
            TextureSetup texture=TextureSetup.singleTexture(owned.target.getColorTextureView(),
                RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));
            // FBO rows have OpenGL orientation; GUI composition flips V, without a global projection change.
            ((GuiGraphicsAccessor)gui).expertpvp$renderState().submitGuiElement(new BlitRenderState(
                RenderPipelines.GUI_TEXTURED,texture,new Matrix3x2f(gui.pose()),x,y,x+width,y+height,
                0,1,1,0,0xFFFFFFFF,null));
            submissions++;return true;
        }catch(AtlasAdmissionDeferred deferred){lastError=deferred.getMessage();return false;
        }catch(RuntimeException ex){
            lastError=ex.getClass().getSimpleName()+": "+ex.getMessage()+" ["+renderStage+", material="+materialKey+"]";
            LOGGER.error("Replay viewport failed at stage {} for material {} at {}us",renderStage,materialKey,selectedTimeUs,ex);
            close();return false;
        }
    }
    private boolean renderTextured(GuiGraphics gui,int x,int y,int width,int height,int w,int h,long selectedTimeUs,
                                   ReplayCamera replayCamera,Resources owned,long drawGeneration,TexturedGeometryProvider provider){
        renderStage="native-geometry";TexturedFrame frame=provider.frame(selectedTimeUs,camera);
        if(resourceGeneration!=ReplayReloadObserver.generation()){lastError="RESOURCE_GENERATION_CHANGED";close();return false;}
        if(owned.meshGeneration!=frame.meshGeneration()){
            owned.meshGeneration=frame.meshGeneration();owned.staticUploadedBytes=0;owned.staticVersions.clear();
        }
        renderStage="mesh-upload";var encoder=RenderSystem.getDevice().createCommandEncoder();
        int staticBytes=0;pendingStaticUploads=0;
        if(!frame.staticChunks().isEmpty()){
            java.util.Set<Long> active=new java.util.HashSet<>();
            for(var chunk:frame.staticChunks()){
                active.add(chunk.meshId());
                if(java.util.Objects.equals(owned.staticVersions.get(chunk.meshId()),chunk.revision()))continue;
                if(chunk.mesh().bytes()<=STATIC_UPLOAD_BYTES-staticBytes){
                    if(chunk.mesh().bytes()>0)uploadTextured(encoder,owned.section,chunk.gpuOffset(),chunk.mesh().vertices(),0,chunk.mesh().bytes(),owned.staging);
                    staticBytes+=chunk.mesh().bytes();owned.staticVersions.put(chunk.meshId(),chunk.revision());
                }else pendingStaticUploads++;
            }
            owned.staticVersions.keySet().retainAll(active);owned.staticUploadedBytes=0;
            for(var chunk:frame.staticChunks())if(java.util.Objects.equals(owned.staticVersions.get(chunk.meshId()),chunk.revision()))owned.staticUploadedBytes+=chunk.mesh().bytes();
        }else if(frame.world().bytes()>0){
            if(owned.staticUploadedBytes>frame.world().bytes())owned.staticUploadedBytes=0;
            staticBytes=Math.min(STATIC_UPLOAD_BYTES,frame.world().bytes()-owned.staticUploadedBytes)/ReplayMeshWriter.QUAD_BYTES*ReplayMeshWriter.QUAD_BYTES;
            if(staticBytes>0){uploadTextured(encoder,owned.section,owned.staticUploadedBytes,frame.world().vertices(),owned.staticUploadedBytes,staticBytes,owned.staging);owned.staticUploadedBytes+=staticBytes;}
            if(owned.staticUploadedBytes<frame.world().bytes())pendingStaticUploads=1;
        }else{owned.staticVersions.clear();owned.staticUploadedBytes=0;}
        if(frame.actors().bytes()>0)uploadTextured(encoder,owned.actors,0,frame.actors().vertices(),0,frame.actors().bytes(),owned.staging);
        if(frame.translucent().bytes()>0)uploadTextured(encoder,owned.transparent,0,frame.translucent().vertices(),0,frame.translucent().bytes(),owned.staging);
        uploadedBytesLastFrame=staticBytes+frame.actors().bytes()+frame.translucent().bytes();
        if(uploadedBytesLastFrame>TEXTURED_STAGING_BYTES)throw new IllegalStateException("Replay upload cap exceeded");
        ByteBuffer uniforms=owned.uniformStaging;uniforms.clear();replayCamera.viewProjection(w/(float)h).get(0,uniforms);
        uniforms.position(64);uniforms.putFloat(-3.5f).putFloat(1.8f).putFloat(3.1f).putFloat((selectedTimeUs%120_000_000L)/1_000_000f);
        uniforms.putFloat(camera.x()).putFloat(camera.y()).putFloat(camera.z()).putFloat(1);uniforms.flip();encoder.writeToBuffer(owned.uniform.slice(),uniforms);
        // TextureManager.getTexture may synchronously upload a cold native resource. Resolve ALL
        // draw bindings before createRenderPass: writeToTexture is illegal inside an active pass.
        renderStage="material-preparation";
        var bindings=new PreparedMaterialBindings<TextureBinding>(512,resolveMaterialTexture(net.minecraft.client.renderer.texture.MissingTextureAtlasSprite.getLocation().toString()));
        if(frame.staticChunks().isEmpty())prepareTextures(bindings,frame.world(),owned.staticUploadedBytes/ReplayMeshWriter.VERTEX_BYTES,false);
        else for(var chunk:frame.staticChunks())if(java.util.Objects.equals(owned.staticVersions.get(chunk.meshId()),chunk.revision()))prepareTextures(bindings,chunk.mesh(),chunk.mesh().vertexCount(),true);
        prepareTextures(bindings,frame.actors(),frame.actors().vertexCount(),false);
        prepareTextures(bindings,frame.translucent(),frame.translucent().vertexCount(),false);
        bindings.seal();if(bindings.limited())provider.materialFallback("TEXTURE_BINDING_LIMIT");
        if(resourceGeneration!=ReplayReloadObserver.generation()){lastError="RESOURCE_GENERATION_CHANGED";close();return false;}
        renderStage="textured-draw";
        int staticVertices=0;
        try(RenderPass pass=encoder.createRenderPass(()->"ExpertReplay native textured viewport",owned.target.getColorTextureView(),OptionalInt.of(0xFF132336),owned.target.getDepthTextureView(),OptionalDouble.of(1))){
            if(failNextDraw){failNextDraw=false;throw new IllegalStateException("Injected replay draw failure");}
            if(closeDuringNextDraw){closeDuringNextDraw=false;close();}
            if(closed||generation!=drawGeneration||resourceGeneration!=ReplayReloadObserver.generation()){if(!closed)close();return false;}
            if(frame.staticChunks().isEmpty()){staticVertices=owned.staticUploadedBytes/ReplayMeshWriter.VERTEX_BYTES;drawTextured(pass,owned,owned.section,frame.world(),staticVertices,bindings);}
            else for(var chunk:frame.staticChunks())if(java.util.Objects.equals(owned.staticVersions.get(chunk.meshId()),chunk.revision())){
                pass.setVertexBuffer(0,owned.section);
                for(var range:chunk.mesh().ranges())if(!range.material().translucent()){drawTexturedRange(pass,owned,range.material(),chunk.gpuOffset()/ReplayMeshWriter.VERTEX_BYTES+range.firstVertex(),range.vertexCount(),bindings);staticVertices+=range.vertexCount();}
            }
            drawTextured(pass,owned,owned.actors,frame.actors(),frame.actors().vertexCount(),bindings);
            drawTextured(pass,owned,owned.transparent,frame.translucent(),frame.translucent().vertexCount(),bindings);
        }
        if(closed||generation!=drawGeneration||resourceGeneration!=ReplayReloadObserver.generation()){if(!closed)close();return false;}
        vertexCount=staticVertices+frame.actors().vertexCount()+frame.translucent().vertexCount();frames++;
        TextureSetup texture=TextureSetup.singleTexture(owned.target.getColorTextureView(),RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));
        ((GuiGraphicsAccessor)gui).expertpvp$renderState().submitGuiElement(new BlitRenderState(RenderPipelines.GUI_TEXTURED,texture,new Matrix3x2f(gui.pose()),x,y,x+width,y+height,0,1,1,0,0xFFFFFFFF,null));
        submissions++;return true;
    }
    private static void uploadTextured(com.mojang.blaze3d.systems.CommandEncoder encoder,GpuBuffer destination,int destinationOffset,
                                       ByteBuffer source,int sourceOffset,int count,ByteBuffer staging){
        ByteBuffer part=source.duplicate();part.position(sourceOffset);part.limit(sourceOffset+count);
        staging.clear();staging.put(part);staging.flip();encoder.writeToBuffer(destination.slice(destinationOffset,count),staging);
    }
    private record TextureBinding(com.mojang.blaze3d.textures.GpuTextureView view,com.mojang.blaze3d.textures.GpuSampler sampler){}
    private void prepareTextures(PreparedMaterialBindings<TextureBinding> bindings,ReplayMeshWriter.Mesh mesh,int availableVertices,boolean opaqueOnly){
        for(var range:mesh.ranges()){
            ReplayMaterial material=range.material();
            if(range.firstVertex()>=availableVertices||(opaqueOnly&&material.translucent()))continue;
            bindings.prepare(material.textureKey(),this::resolveMaterialTexture);
            String foilKey=foilKey(material.foil());
            if(foilKey!=null)bindings.prepare(foilKey,this::resolveMaterialTexture);
        }
    }
    private static String foilKey(ReplayMaterial.Foil foil){
        return switch(foil){
            case NONE->null;
            case ITEM->ITEM_FOIL;
            case ARMOR->ARMOR_FOIL;
        };
    }
    private TextureBinding resolveMaterialTexture(String textureKey){
        materialKey=textureKey;Identifier key=Identifier.parse(textureKey);
        var texture=ReplayCachedSkinResources.isSkinTexturePath(key)?ReplayCachedSkinResources.textureIfPresent(key):Minecraft.getInstance().getTextureManager().getTexture(key);
        if(texture==null){
            if(geometry instanceof TexturedGeometryProvider provider)provider.materialFallback("MISSING_SKIN_CACHE_TEXTURE");
            texture=Minecraft.getInstance().getTextureManager().getTexture(net.minecraft.client.resources.DefaultPlayerSkin.getDefaultSkin().body().texturePath());
        }
        if(ReplayAtlasSnapshotPolicy.selected(textureKey))return atlasSnapshot(textureKey,texture);
        var sampler=textureKey.equals(ITEM_FOIL)||textureKey.equals(ARMOR_FOIL)
            ?RenderSystem.getSamplerCache().getRepeat(FilterMode.LINEAR):texture.getSampler();
        return new TextureBinding(texture.getTextureView(),sampler);
    }
    private TextureBinding atlasSnapshot(String key,net.minecraft.client.renderer.texture.AbstractTexture source){
        if(atlasResources!=null){var existing=atlasResources.atlasCopies.get(key);if(existing!=null){
            if(geometry instanceof TexturedGeometryProvider provider)provider.materialFallback("HELD_NATIVE_ATLAS_PHASE");
            return new TextureBinding(existing.view,existing.sampler);
        }}
        GpuTexture original=source.getTexture();ReplayAtlasSnapshotPolicy.Plan plan;
        try{
            long available=ReplayAtlasSnapshotPolicy.MAX_BYTES-(atlasResources==null?0:atlasResources.bytes);
            long base=ReplayAtlasSnapshotPolicy.levelBytes(original.getWidth(0),original.getHeight(0));
            boolean copyMipLevels=original instanceof GlTexture
                &&(GL.getCapabilities().OpenGL43||GL.getCapabilities().GL_ARB_copy_image);
            if(!copyMipLevels)available=Math.min(available,base);
            String otherKey=key.equals(ReplayAtlasSnapshotPolicy.BLOCKS)?ReplayAtlasSnapshotPolicy.ITEMS:ReplayAtlasSnapshotPolicy.BLOCKS;
            if(atlasResources==null||!atlasResources.atlasCopies.containsKey(otherKey)){
                Identifier otherId=otherKey.equals(ReplayAtlasSnapshotPolicy.BLOCKS)?AtlasIds.BLOCKS:AtlasIds.ITEMS;
                GpuTexture other=Minecraft.getInstance().getAtlasManager().getAtlasOrThrow(otherId).getTexture();
                if(other!=null&&other.getFormat()==TextureFormat.RGBA8&&other.getDepthOrLayers()==1&&(other.usage()&GpuTexture.USAGE_COPY_SRC)!=0){
                    long otherBase=ReplayAtlasSnapshotPolicy.levelBytes(other.getWidth(0),other.getHeight(0));
                    available=ReplayAtlasSnapshotPolicy.reserveOtherBase(available,base,otherBase);
                }
            }
            plan=ReplayAtlasSnapshotPolicy.plan(original.getWidth(0),original.getHeight(0),original.getDepthOrLayers(),original.getMipLevels(),
                original.getFormat()==TextureFormat.RGBA8,(original.usage()&GpuTexture.USAGE_COPY_SRC)!=0,available);
            if(!ReplayAtlasSnapshotPolicy.fits(plan,atlasResources==null?0:atlasResources.bytes,atlasResources==null?0:atlasResources.atlasCopies.size()))throw new IllegalArgumentException("Combined native atlas snapshot cap");
        }catch(IllegalArgumentException unsupported){
            if(geometry instanceof TexturedGeometryProvider provider)provider.materialFallback("UNSUPPORTED_ATLAS_SNAPSHOT_METADATA_OR_CAP");
            var missing=Minecraft.getInstance().getTextureManager().getTexture(net.minecraft.client.renderer.texture.MissingTextureAtlasSprite.getLocation());
            return new TextureBinding(missing.getTextureView(),missing.getSampler());
        }
        if(retirementCount>=MAX_RETIREMENTS||plan.bytes()>MAX_OWNED_GPU_BYTES-allOwnedGpuBytes)throw new AtlasAdmissionDeferred();
        if(atlasResources==null)atlasResources=new Resources();
        // Charge before native allocation. Even a partially initialized failed copy retires behind a fence.
        atlasResources.bytes+=plan.bytes();allOwnedGpuBytes+=plan.bytes();
        AtlasCopy copy=new AtlasCopy();atlasResources.atlasCopies.put(key,copy);
        var device=RenderSystem.getDevice();
        copy.texture=device.createTexture(()->"ExpertReplay held atlas "+key,GpuTexture.USAGE_COPY_DST|GpuTexture.USAGE_TEXTURE_BINDING,
            TextureFormat.RGBA8,plan.width(),plan.height(),1,plan.copiedMipLevels());
        copy.view=device.createTextureView(copy.texture);
        copy.sampler=RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST,plan.copiedMipLevels()>1);
        if(plan.copiedMipLevels()==1){
            device.createCommandEncoder().copyTextureToTexture(original,copy.texture,0,0,0,0,0,plan.width(),plan.height());
        }else{
            // In 1.21.11 the GL command encoder attaches level zero even when passed a nonzero level.
            int sourceId=((GlTexture)original).glId(),copyId=((GlTexture)copy.texture).glId();
            for(int level=0;level<plan.copiedMipLevels();level++){
                GL43C.glCopyImageSubData(sourceId,GL11C.GL_TEXTURE_2D,level,0,0,0,
                    copyId,GL11C.GL_TEXTURE_2D,level,0,0,0,original.getWidth(level),original.getHeight(level),1);
            }
        }
        copy.evidence=new AtlasSnapshot(key,plan.width(),plan.height(),plan.sourceMipLevels(),plan.copiedMipLevels(),"RGBA8",plan.bytes(),resourceGeneration,System.identityHashCode(original),System.identityHashCode(copy.texture));
        atlasEvidence=atlasResources.atlasCopies.values().stream().map(value->value.evidence).filter(java.util.Objects::nonNull).toList();
        if(geometry instanceof TexturedGeometryProvider provider)provider.materialFallback("HELD_NATIVE_ATLAS_PHASE");
        return new TextureBinding(copy.view,copy.sampler);
    }
    private void drawTextured(RenderPass pass,Resources owned,GpuBuffer buffer,ReplayMeshWriter.Mesh mesh,int availableVertices,PreparedMaterialBindings<TextureBinding> bindings){
        if(availableVertices==0)return;pass.setVertexBuffer(0,buffer);
        for(var range:mesh.ranges()){
            int count=Math.min(range.vertexCount(),availableVertices-range.firstVertex());if(count<=0)continue;
            drawTexturedRange(pass,owned,range.material(),range.firstVertex(),count,bindings);
        }
    }
    private void drawTexturedRange(RenderPass pass,Resources owned,ReplayMaterial material,int first,int count,PreparedMaterialBindings<TextureBinding> bindings){
        materialKey=material.textureKey();
        String foilKey=foilKey(material.foil());
        var foil=foilKey==null?null:bindings.optionalTexture(foilKey);
        var pipelines=foil==null?TEXTURED_PIPELINES:FOIL_PIPELINES;
        pass.setPipeline(pipelines[material.layer().ordinal()]);pass.setUniform("ReplayView",owned.uniform);
        var texture=bindings.texture(materialKey);
        pass.bindTexture("ReplayTexture",texture.view(),texture.sampler());
        if(foil!=null)pass.bindTexture("ReplayFoil",foil.view(),foil.sampler());
        pass.draw(first,count);texturedDrawCalls++;
    }
    private static void draw(RenderPass pass,GpuBuffer vertices,int count){if(count>0){pass.setVertexBuffer(0,vertices);pass.draw(0,count);}}
    private void retire(){
        if(resources==null)return;
        Resources old=resources;resources=null;retireResources(old);
    }
    private void retireResources(Resources old){
        if(failNextResourceClose){failNextResourceClose=false;old.injectCloseFailure=true;}
        retiredBytes+=old.bytes;
        retiredNativeBytes+=old.nativeBytes;retirementCount++;
        WAITING_FOR_GUI_DRAIN.addLast(new Retirement(this,old));
    }
    /** Called at GuiRenderer.render TAIL, after queued GUI samples have actually been submitted. */
    public static void endFrame(){
        RenderSystem.assertOnRenderThread();
        int retries=FAILED_RESOURCE_RELEASE.size();
        for(int i=0;i<retries;i++){
            Retirement pending=FAILED_RESOURCE_RELEASE.removeFirst();
            if(pending.resources.retirement.status().retryExhausted())FAILED_RESOURCE_RELEASE.addLast(pending);else releaseResources(pending);
        }
        while(!WAITING_FOR_GUI_DRAIN.isEmpty()){
            Retirement retired=WAITING_FOR_GUI_DRAIN.removeFirst();
            RenderSystem.queueFencedTask(()->releaseResources(retired));
        }
        int sceneRetries=FAILED_SCENE_RELEASE.size();
        for(int i=0;i<sceneRetries;i++){
            var pending=FAILED_SCENE_RELEASE.removeFirst();if(pending.status().retryExhausted())FAILED_SCENE_RELEASE.addLast(pending);else releaseScene(pending);
        }
        while(!WAITING_SCENE_RELEASE.isEmpty()){
            var release=WAITING_SCENE_RELEASE.removeFirst();RenderSystem.queueFencedTask(()->releaseScene(release));
        }
    }
    private static void releaseResources(Retirement pending){
        if(pending.resources.destroy()){
            long bytes=pending.resources.bytes;pending.owner.retiredBytes-=bytes;pending.owner.retiredNativeBytes-=pending.resources.nativeBytes;
            allOwnedGpuBytes-=bytes;allOwnedNativeStagingBytes-=pending.resources.nativeBytes;retirementCount--;
        }else{
            FAILED_RESOURCE_RELEASE.addLast(pending);pending.owner.retirementFailures++;pending.owner.lastError="Resource retirement pending: "+pending.resources.retirement.status().pending()+"; "+pending.resources.retirement.status().firstFailure();
        }
    }
    private static void releaseScene(ReplayResourceRetirement release){
        if(release.attempt())sceneReleaseCount--;else{FAILED_SCENE_RELEASE.addLast(release);org.slf4j.LoggerFactory.getLogger("ExpertReplay").error("Owned scene release remains pending",release.status().firstFailure());}
    }
    /** Admission happens before transferring another strong scene. No blocking close or forced fence. */
    public static boolean canRetireScene(){RenderSystem.assertOnRenderThread();return sceneReleaseCount<MAX_RETIREMENTS;}
    public static void retireScene(AutoCloseable release){
        RenderSystem.assertOnRenderThread();if(!canRetireScene())throw new IllegalStateException("Scene retirement busy");
        sceneReleaseCount++;WAITING_SCENE_RELEASE.addLast(new ReplayResourceRetirement(List.of(new ReplayResourceRetirement.Handle("scene-lease",java.util.Objects.requireNonNull(release)))));
    }
    /** Eight admitted providers plus eight replaced scenes bound the close-only reserve. */
    public static void retireSceneOnClose(AutoCloseable release){
        RenderSystem.assertOnRenderThread();if(sceneReleaseCount>=MAX_RETIREMENTS*2)throw new IllegalStateException("Scene close retirement reserve exhausted");
        sceneReleaseCount++;WAITING_SCENE_RELEASE.addLast(new ReplayResourceRetirement(List.of(new ReplayResourceRetirement.Handle("scene-close",java.util.Objects.requireNonNull(release)))));
    }
    @Override public void close(){
        RenderSystem.assertOnRenderThread();if(closed)return;closed=true;generation++;retire();
        if(atlasResources!=null){Resources old=atlasResources;atlasResources=null;retireResources(old);}
        try{geometry.close();}catch(RuntimeException ex){lastError+=(lastError.isEmpty()?"":"; ")+"Geometry close: "+ex;}
    }
}
