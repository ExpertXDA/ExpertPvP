package dev.expertpvp.test;

import dev.expertpvp.replay.capture.platform.ClientCaptureHooks;
import dev.expertpvp.replay.model.EprjModel.SectionPos;
import dev.expertpvp.replay.model.EprjModel.SectionRef;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundForgetLevelChunkPacket;
import net.minecraft.network.protocol.game.ClientboundSetChunkCacheCenterPacket;
import net.minecraft.util.BitStorage;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;

import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntConsumer;

/**
 * Native fixture driver authored by the platform adapter author, not an independent oracle.
 * The main acceptance test reopens EPRJ and checks these native observations itself.
 * Packet fixtures originate only on the controlled integrated server and use its real recipient connection.
 */
public final class ReplayP2BlockDriver {
    private ReplayP2BlockDriver() { }

    public record ExpectedChange(String label, BlockPos position, String before, String after) { }
    public record Result(Map<String,Object> evidence, List<ExpectedChange> expected) {
        public Result { evidence=Collections.unmodifiableMap(new LinkedHashMap<>(evidence));expected=List.copyOf(expected); }
    }

    public static Result run(ClientGameTestContext ctx, TestSingleplayerContext world,
                             ReplayP2Runtime.Session session, BlockPos marker) {
        Map<String,Object> evidence=new LinkedHashMap<>();List<ExpectedChange> expected=new ArrayList<>();
        BlockPos sectionCell=marker.offset(1,0,0).immutable(),paletteCell=marker.offset(2,0,0).immutable();
        SectionPos section=position(marker);
        check(position(sectionCell).equals(section)&&position(paletteCell).equals(section),"Marker needs two adjacent fixture cells in the same section");
        ctx.runOnClient(mc->{
            check(session.adapter!=null&&session.adapter.active(),"BlockDriver needs an active native adapter");
            session.probes.add(marker.immutable());session.probes.add(sectionCell);session.probes.add(paletteCell);
        });
        ctx.waitFor(mc->session.adapter.sectionRef(section).isPresent(),200);
        observe(ctx,session,"block-before");
        String initial=block(ctx,marker);
        check(initial.equals(key(Blocks.STONE.defaultBlockState())),"Native marker must initially be STONE, was "+initial);
        evidence.put("provenance","Platform-author fixture driver; native oracle and EPRJ assertions owned by main QA");
        evidence.put("initialMarker",initial);
        evidence.put("initialSectionRef",ctx.computeOnClient(mc->reference(session,section)));

        // Same native server bundle, same cell, two successful commits before END sampling.
        world.getServer().runOnServer(server->{
            var player=server.getPlayerList().getPlayers().getFirst();
            player.connection.send(new ClientboundBundlePacket(List.of(
                new ClientboundBlockUpdatePacket(marker,Blocks.AIR.defaultBlockState()),
                new ClientboundBlockUpdatePacket(marker,Blocks.OBSIDIAN.defaultBlockState()))));
        });
        ctx.waitFor(mc->mc.level!=null&&mc.level.getBlockState(marker).is(Blocks.OBSIDIAN),200);
        observe(ctx,session,"block-after");
        expected.add(new ExpectedChange("block-after",marker.immutable(),initial,key(Blocks.AIR.defaultBlockState())));
        expected.add(new ExpectedChange("block-after",marker.immutable(),key(Blocks.AIR.defaultBlockState()),key(Blocks.OBSIDIAN.defaultBlockState())));
        evidence.put("serverBundle",List.of("minecraft:air","minecraft:obsidian"));

        Map<String,Object> noOp=ctx.computeOnClient(mc->{
            var before=session.adapter.diagnostics();var chunk=mc.level.getChunkAt(marker);
            BlockState result=chunk.setBlockState(marker,Blocks.OBSIDIAN.defaultBlockState(),0);
            var after=session.adapter.diagnostics();
            check(result==null,"Native LevelChunk no-op must retain vanilla null return");
            check(after.commits()==before.commits(),"Native no-op generated a capture commit");
            check(after.noops()>before.noops(),"Native no-op did not traverse observed storage setter");
            return Map.<String,Object>of("returnedNull",true,"commitsBefore",before.commits(),"commitsAfter",after.commits(),
                "noopsBefore",before.noops(),"noopsAfter",after.noops());
        });
        observe(ctx,session,"block-noop");evidence.put("nativeNoop",noOp);

        observe(ctx,session,"direct-before");
        List<ExpectedChange> direct=ctx.computeOnClient(mc->{
            List<ExpectedChange> changes=new ArrayList<>();var chunk=mc.level.getChunkAt(marker);var nativeSection=section(chunk,marker);
            BlockState a=nativeSection.getBlockState(x(sectionCell),y(sectionCell),z(sectionCell));
            BlockState b=nativeSection.getBlockState(x(paletteCell),y(paletteCell),z(paletteCell));
            BlockState first=a.is(Blocks.GOLD_BLOCK)?Blocks.DIAMOND_BLOCK.defaultBlockState():Blocks.GOLD_BLOCK.defaultBlockState();
            BlockState second=b.is(Blocks.GLASS)?Blocks.BLUE_STAINED_GLASS.defaultBlockState():Blocks.GLASS.defaultBlockState();
            BlockState returned=nativeSection.setBlockState(x(sectionCell),y(sectionCell),z(sectionCell),first);
            check(returned==a,"Section setter changed native old-state return");
            changes.add(change("direct-after",sectionCell,a,first));
            nativeSection.getStates().set(x(paletteCell),y(paletteCell),z(paletteCell),second);
            changes.add(change("direct-after",paletteCell,b,second));
            // Paired immediate edits exercise Java-stack before ownership rather than one mutable global pending slot.
            BlockState temporary=first.is(Blocks.OBSIDIAN)?Blocks.STONE.defaultBlockState():Blocks.OBSIDIAN.defaultBlockState();
            returned=nativeSection.getStates().getAndSet(x(sectionCell),y(sectionCell),z(sectionCell),temporary);
            check(returned==first,"Palette getAndSet changed native old-state return");
            changes.add(change("direct-after",sectionCell,first,temporary));
            returned=nativeSection.getStates().getAndSet(x(sectionCell),y(sectionCell),z(sectionCell),first);
            check(returned==temporary,"Paired palette getAndSet lost its own before state");
            changes.add(change("direct-after",sectionCell,temporary,first));
            return changes;
        });
        expected.addAll(direct);observe(ctx,session,"direct-after");
        evidence.put("directOperations",List.of("LevelChunkSection.setBlockState","PalettedContainer.set","PalettedContainer.getAndSet x2"));

        // Server/detached/biome containers are genuine native setters, but are outside registered client block-state ownership.
        Map<String,Object> exclusions=ctx.computeOnClient(mc->{
            var before=session.adapter.diagnostics();var nativeSection=section(mc.level.getChunkAt(marker),marker);
            PalettedContainer<BlockState> detached=nativeSection.getStates().copy();
            detached.set(0,0,0,Blocks.STONE.defaultBlockState());detached.getAndSet(0,0,0,Blocks.OBSIDIAN.defaultBlockState());
            boolean biomeSetter=false;
            if(nativeSection.getBiomes() instanceof PalettedContainer<?> raw){
                @SuppressWarnings("unchecked") PalettedContainer<Holder<Biome>> biomes=(PalettedContainer<Holder<Biome>>)raw;
                Holder<Biome> same=biomes.get(0,0,0);biomes.set(0,0,0,same);biomeSetter=true;
            }
            AtomicReference<Throwable> foreignFailure=new AtomicReference<>();
            Thread foreign=new Thread(()->{try{detached.set(1,0,0,Blocks.GLASS.defaultBlockState());}catch(Throwable failure){foreignFailure.set(failure);}},"P2-detached-palette-fixture");
            foreign.start();try{foreign.join(5000);}catch(InterruptedException failure){Thread.currentThread().interrupt();throw new AssertionError(failure);}
            check(!foreign.isAlive()&&foreignFailure.get()==null,"Detached foreign native operation failed: "+foreignFailure.get());
            var after=session.adapter.diagnostics();
            check(after.commits()==before.commits()&&after.noops()==before.noops(),"Unregistered/biome native setters entered the block journal");
            check(after.foreignThreadWrites()==before.foreignThreadWrites(),"Detached foreign container caused a false continuity loss");
            return Map.<String,Object>of("biomeNativeSetter",biomeSetter,"detachedSetters",3,"foreignDetachedSetter",true,
                "commitsBefore",before.commits(),"commitsAfter",after.commits(),"noopsBefore",before.noops(),"noopsAfter",after.noops(),
                "foreignBefore",before.foreignThreadWrites(),"foreignAfter",after.foreignThreadWrites());
        });
        long serverCommitBefore=ctx.computeOnClient(mc->session.adapter.diagnostics().commits());
        world.getServer().runOnServer(server->{
            var level=server.getPlayerList().getPlayers().getFirst().level();var nativeSection=section(level.getChunkAt(marker),marker);
            BlockState old=nativeSection.getBlockState(x(paletteCell),y(paletteCell),z(paletteCell));
            BlockState temporary=old.is(Blocks.GOLD_BLOCK)?Blocks.OBSIDIAN.defaultBlockState():Blocks.GOLD_BLOCK.defaultBlockState();
            check(nativeSection.setBlockState(x(paletteCell),y(paletteCell),z(paletteCell),temporary)==old,"Server native setter old-state mismatch");
            check(nativeSection.setBlockState(x(paletteCell),y(paletteCell),z(paletteCell),old)==temporary,"Server native restore old-state mismatch");
        });
        long serverCommitAfter=ctx.computeOnClient(mc->session.adapter.diagnostics().commits());
        check(serverCommitAfter==serverCommitBefore,"Server-side native section setters entered client block journal");
        evidence.put("exclusions",exclusions);evidence.put("serverNativeSetters",Map.of("count",2,"commitsBefore",serverCommitBefore,"commitsAfter",serverCommitAfter));
        evidence.put("activeNativeException",ctx.computeOnClient(mc->nativeExceptionDelegation()));

        observe(ctx,session,"bulk-before");
        BulkIdentity before=ctx.computeOnClient(mc->identity(mc.level.getChunkAt(marker),marker,session,section));
        AtomicReference<Map<String,String>> serverTruth=new AtomicReference<>();
        world.getServer().runOnServer(server->{
            var player=server.getPlayerList().getPlayers().getFirst();var level=player.level();var chunk=level.getChunkAt(marker);
            Map<String,String> nativeStates=new LinkedHashMap<>();
            for(BlockPos p:List.of(marker,sectionCell,paletteCell))nativeStates.put(coordinate(p),key(level.getBlockState(p)));
            serverTruth.set(Map.copyOf(nativeStates));
            player.connection.send(new ClientboundLevelChunkWithLightPacket(chunk,level.getChunkSource().getLightEngine(),null,null));
        });
        ctx.waitFor(mc->session.adapter.sectionRef(section).map(ref->ref.incarnationId()!=before.ref.incarnationId()).orElse(false),200);
        observe(ctx,session,"bulk-after");
        BulkIdentity after=ctx.computeOnClient(mc->identity(mc.level.getChunkAt(marker),marker,session,section));
        check(before.chunk==after.chunk,"Full chunk replacement fixture did not reuse native chunk identity");
        check(before.section==after.section,"Full chunk replacement fixture did not reuse native section identity");
        check(before.ref.incarnationId()!=after.ref.incarnationId(),"Bulk read reused capture incarnation");
        evidence.put("bulkReplacement",Map.of("chunkBefore",System.identityHashCode(before.chunk),"chunkAfter",System.identityHashCode(after.chunk),
            "sectionBefore",System.identityHashCode(before.section),"sectionAfter",System.identityHashCode(after.section),
            "incarnationBefore",before.ref.incarnationId(),"incarnationAfter",after.ref.incarnationId(),"serverNativeStates",serverTruth.get()));
        // A normal server unload must remove client availability and terminate the previous incarnation.
        observe(ctx,session,"unload-before");BulkIdentity beforeUnload=after;
        try{
            world.getServer().runOnServer(server->{var player=server.getPlayerList().getPlayers().getFirst();player.connection.send(new ClientboundForgetLevelChunkPacket(new ChunkPos(marker)));});
            ctx.waitFor(mc->mc.level.getChunkSource().getChunk(section.x(),section.z(),false)==null,200);
            observe(ctx,session,"unload-after");
            check(ctx.computeOnClient(mc->session.adapter.sectionRef(section).isEmpty()),"Native chunk unload retained adapter source");
        }finally{restoreChunk(world,marker,false);}
        ctx.waitFor(mc->session.adapter.sectionRef(section).isPresent(),200);observe(ctx,session,"unload-restored");
        BulkIdentity restored=ctx.computeOnClient(mc->identity(mc.level.getChunkAt(marker),marker,session,section));
        check(restored.ref.incarnationId()!=beforeUnload.ref.incarnationId(),"Native unload/reload reused capture incarnation");
        evidence.put("chunkUnload",Map.of("chunkBefore",System.identityHashCode(beforeUnload.chunk),"chunkRestored",System.identityHashCode(restored.chunk),
            "incarnationBefore",beforeUnload.ref.incarnationId(),"incarnationRestored",restored.ref.incarnationId()));

        // Shrinking radius alone cannot evict this 6x4x6 ROI: vanilla's smallest storage radius is 5.
        // Controlled cache-center packets exercise availability/liveness loss while player and capture bounds stay fixed.
        observe(ctx,session,"evict-before");BulkIdentity beforeEvict=restored;
        try{
            world.getServer().runOnServer(server->{var player=server.getPlayerList().getPlayers().getFirst();var c=player.chunkPosition();
                player.connection.send(new ClientboundSetChunkCacheCenterPacket(c.x+32,c.z+32));});
            ctx.waitFor(mc->mc.level.getChunkSource().getChunk(section.x(),section.z(),false)==null,200);
            observe(ctx,session,"evict-after");
            check(ctx.computeOnClient(mc->session.adapter.sectionRef(section).isEmpty()),"Out-of-cache-range chunk retained adapter source");
        }finally{restoreChunk(world,marker,true);}
        ctx.waitFor(mc->session.adapter.sectionRef(section).isPresent(),200);observe(ctx,session,"evict-restored");
        BulkIdentity afterEvict=ctx.computeOnClient(mc->identity(mc.level.getChunkAt(marker),marker,session,section));
        check(beforeEvict.ref.incarnationId()!=afterEvict.ref.incarnationId(),"Native cache-range loss/reacquire reused capture incarnation");
        evidence.put("cacheAvailabilityEviction",Map.of("method","controlled server cache-center packets; player/capture bounds fixed", "centerOffsetChunks",32,
            "chunkBefore",System.identityHashCode(beforeEvict.chunk),"chunkRestored",System.identityHashCode(afterEvict.chunk),
            "incarnationBefore",beforeEvict.ref.incarnationId(),"incarnationRestored",afterEvict.ref.incarnationId()));
        evidence.put("viewRadiusShrink",Map.of("status","NOT_RUN","reason","Vanilla minimum storage radius5 exceeds ROI horizontal half-span3; native cache-center availability loss tested separately"));
        return new Result(evidence,expected);
    }

    private static void restoreChunk(TestSingleplayerContext world,BlockPos marker,boolean center){
        world.getServer().runOnServer(server->{
            var player=server.getPlayerList().getPlayers().getFirst();var level=player.level();
            if(center){var c=player.chunkPosition();player.connection.send(new ClientboundSetChunkCacheCenterPacket(c.x,c.z));}
            player.connection.send(new ClientboundLevelChunkWithLightPacket(level.getChunkAt(marker),level.getChunkSource().getLightEngine(),null,null));
        });
    }

    private record BulkIdentity(LevelChunk chunk,LevelChunkSection section,SectionRef ref) { }
    private static BulkIdentity identity(LevelChunk chunk,BlockPos p,ReplayP2Runtime.Session session,SectionPos pos){
        return new BulkIdentity(chunk,section(chunk,p),session.adapter.sectionRef(pos).orElseThrow());
    }
    private static String reference(ReplayP2Runtime.Session session,SectionPos pos){return session.adapter.sectionRef(pos).orElseThrow().toString();}
    private static void observe(ClientGameTestContext ctx,ReplayP2Runtime.Session session,String label){
        ctx.runOnClient(mc->session.observeNextTick(label));ctx.waitFor(mc->session.observed(label),200);
        check(session.failure.isBlank(),"Capture failed during "+label+": "+session.failure);
    }
    private static ExpectedChange change(String label,BlockPos position,BlockState before,BlockState after){return new ExpectedChange(label,position.immutable(),key(before),key(after));}
    private static String block(ClientGameTestContext ctx,BlockPos pos){return ctx.computeOnClient(mc->key(mc.level.getBlockState(pos)));}
    private static String key(BlockState state){return ReplayP2Runtime.canonical(state);}
    private static String coordinate(BlockPos p){return p.getX()+","+p.getY()+","+p.getZ();}
    private static SectionPos position(BlockPos p){return new SectionPos(Math.floorDiv(p.getX(),16),Math.floorDiv(p.getY(),16),Math.floorDiv(p.getZ(),16));}
    private static LevelChunkSection section(LevelChunk chunk,BlockPos p){return chunk.getSection(chunk.getSectionIndex(p.getY()));}
    private static int x(BlockPos p){return p.getX()&15;}private static int y(BlockPos p){return p.getY()&15;}private static int z(BlockPos p){return p.getZ()&15;}
    private static void check(boolean condition,String detail){if(!condition)throw new AssertionError(detail);}

    /** Active observer path must preserve original native failure identity and never retry the original operation. */
    private static Map<String,Object> nativeExceptionDelegation(){
        check(ClientCaptureHooks.active(),"Exception fixture requires the active router");
        IllegalArgumentException original=new IllegalArgumentException("P2 native BitStorage fixture failure");
        ThrowingStorage storage=new ThrowingStorage(original);Throwable got=null,set=null;
        try{ClientCaptureHooks.storageGetAndSet(null,storage,19,7,null);}catch(Throwable failure){got=failure;}
        try{ClientCaptureHooks.storageSet(null,storage,23,9,null);}catch(Throwable failure){set=failure;}
        check(got==original&&set==original&&storage.getAndSetCalls==1&&storage.setCalls==1,"Active observer swallowed/replaced/retried native exception");
        return Map.of("sameExceptionIdentity",true,"getAndSetCalls",storage.getAndSetCalls,"setCalls",storage.setCalls,"getAndSetIndex",storage.getAndSetIndex,"setIndex",storage.setIndex);
    }
    private static final class ThrowingStorage implements BitStorage {
        private final RuntimeException failure;int getAndSetCalls,setCalls,getAndSetIndex,setIndex;
        ThrowingStorage(RuntimeException failure){this.failure=failure;}
        public int getAndSet(int index,int value){getAndSetCalls++;getAndSetIndex=index;throw failure;}
        public void set(int index,int value){setCalls++;setIndex=index;throw failure;}
        public int get(int index){throw new AssertionError("Native exception fixture must not read back storage");}
        public long[] getRaw(){throw new AssertionError();}public int getSize(){return 4096;}public int getBits(){return 4;}
        public void getAll(IntConsumer consumer){throw new AssertionError();}public void unpack(int[] target){throw new AssertionError();}public BitStorage copy(){throw new AssertionError();}
    }
}
