package dev.expertpvp.test.p6.candidate.mixin;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.expertpvp.replay.capture.platform.ClientCaptureHooks;
import dev.expertpvp.test.p6.shared.ReplayP6Samples;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.chunk.*;
import org.spongepowered.asm.mixin.Mixin;
/** Measures pure dispatch/allocation too. storageSet/GetAndSet contain the native original and are deliberately excluded. */
@Mixin(value=ClientCaptureHooks.class,remap=false)
public abstract class ReplayP6CaptureRouterTimingMixin {
    private static int p6$enter(){return ReplayP6Samples.enter(ReplayP6Samples.MODULE|ReplayP6Samples.RECORDER);}
    @WrapMethod(method="active") private static boolean p6$active(Operation<Boolean> original){int m=p6$enter();try{return original.call();}finally{ReplayP6Samples.exit(m);}}
    @WrapMethod(method="paletteBefore") private static Object p6$before(PalettedContainer<?> palette,int index,Operation<Object> original){int m=p6$enter();try{return original.call(palette,index);}finally{ReplayP6Samples.exit(m);}}
    @WrapMethod(method="paletteCommit") private static void p6$commit(PalettedContainer<?> palette,int index,Object before,Object after,Operation<Void> original){int m=p6$enter();try{original.call(palette,index,before,after);}finally{ReplayP6Samples.exit(m);}}
    @WrapMethod(method={"bulkReadHead","bulkReadReturn"}) private static void p6$bulk(Object source,Operation<Void> original){int m=p6$enter();try{original.call(source);}finally{ReplayP6Samples.exit(m);}}
    @WrapMethod(method={"chunkBulkHead","chunkBulkReturn","chunkAvailable","chunkUnloaded","chunkAuxChanged"}) private static void p6$chunk(LevelChunk source,Operation<Void> original){int m=p6$enter();try{original.call(source);}finally{ReplayP6Samples.exit(m);}}
    @WrapMethod(method="sectionAuxChanged") private static void p6$section(LevelChunkSection source,Operation<Void> original){int m=p6$enter();try{original.call(source);}finally{ReplayP6Samples.exit(m);}}
    @WrapMethod(method="lightChanged") private static void p6$light(net.minecraft.core.SectionPos pos,LightLayer layer,Operation<Void> original){int m=p6$enter();try{original.call(pos,layer);}finally{ReplayP6Samples.exit(m);}}
    @WrapMethod(method="entityAdded") private static void p6$entity(Entity entity,Operation<Void> original){int m=p6$enter();try{original.call(entity);}finally{ReplayP6Samples.exit(m);}}
    @WrapMethod(method={"entityRemoved","entityTeleported"}) private static void p6$id(int id,Operation<Void> original){int m=p6$enter();try{original.call(id);}finally{ReplayP6Samples.exit(m);}}
    @WrapMethod(method={"localPlayerTeleported","enterServerChange","exitServerChange","viewChanged"}) private static void p6$context(Operation<Void> original){int m=p6$enter();try{original.call();}finally{ReplayP6Samples.exit(m);}}
}
