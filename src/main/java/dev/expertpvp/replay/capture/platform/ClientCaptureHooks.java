package dev.expertpvp.replay.capture.platform;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.chunk.*;
import net.minecraft.util.BitStorage;

/** Constant null branch while disabled. No jobs, DTOs, registry lookup or live reads on the OFF path. */
public final class ClientCaptureHooks {
    private static volatile ClientCaptureAdapter active;
    private ClientCaptureHooks(){}
    static void install(ClientCaptureAdapter adapter){if(active!=null&&active!=adapter)throw new IllegalStateException("Another capture adapter is active");active=adapter;}
    static void uninstall(ClientCaptureAdapter adapter){if(active==adapter)active=null;}
    public static boolean active(){var adapter=active;return adapter!=null&&adapter.active();}
    public static void paletteCommit(PalettedContainer<?> palette,int index,Object before,Object after){var a=active;if(a!=null&&a.active())a.runObserverWork(()->a.paletteCommit(palette,index,before,after));}
    public static Object paletteBefore(PalettedContainer<?> palette,int index){
        var a=active;if(a==null||!a.active())return null;
        if(!a.clientThread())return a.paletteBefore(palette,index);
        Object[] result=new Object[1];a.runObserverWork(()->result[0]=a.paletteBefore(palette,index));return result[0];
    }
    /** These are original game operations delegated exactly once; the observer never changes their args/result/exception. */
    public static int storageGetAndSet(PalettedContainer<?> palette,BitStorage storage,int index,int value,Object after){
        if(!active())return storage.getAndSet(index,value);
        Object before=paletteBefore(palette,index);int old=storage.getAndSet(index,value);
        if(before!=null)paletteCommit(palette,index,before,after);return old;
    }
    public static void storageSet(PalettedContainer<?> palette,BitStorage storage,int index,int value,Object after){
        if(!active()){storage.set(index,value);return;}
        Object before=paletteBefore(palette,index);storage.set(index,value);if(before!=null)paletteCommit(palette,index,before,after);
    }
    public static void bulkReadHead(Object source){var a=active;if(a!=null&&a.active())a.runObserverWork(()->a.bulkReadHead(source));}
    public static void bulkReadReturn(Object source){var a=active;if(a!=null&&a.active())a.runObserverWork(()->a.bulkReadReturn(source));}
    public static void chunkBulkHead(LevelChunk chunk){var a=active;if(a!=null&&a.active())a.runObserverWork(()->a.chunkBulkHead(chunk));}
    public static void chunkBulkReturn(LevelChunk chunk){var a=active;if(a!=null&&a.active())a.runObserverWork(()->a.chunkBulkReturn(chunk));}
    public static void chunkAvailable(LevelChunk chunk){var a=active;if(a!=null&&a.active())a.runObserverWork(()->a.chunkAvailable(chunk));}
    public static void chunkUnloaded(LevelChunk chunk){var a=active;if(a!=null&&a.active())a.runObserverWork(()->a.chunkUnloaded(chunk));}
    public static void chunkAuxChanged(LevelChunk chunk){var a=active;if(a!=null&&a.active())a.runObserverWork(()->a.chunkAuxChanged(chunk));}
    public static void sectionAuxChanged(LevelChunkSection section){var a=active;if(a!=null&&a.active())a.runObserverWork(()->a.sectionAuxChanged(section));}
    public static void lightChanged(net.minecraft.core.SectionPos position,LightLayer layer){var a=active;if(a!=null&&a.active())a.runObserverWork(()->a.lightChanged(position,layer));}
    public static void entityAdded(Entity entity){var a=active;if(a!=null&&a.active())a.runObserverWork(()->a.entityAdded(entity));}
    public static void entityRemoved(int id){var a=active;if(a!=null&&a.active())a.runObserverWork(()->a.entityRemoved(id));}
    public static void entityTeleported(int id){var a=active;if(a!=null&&a.active())a.runObserverWork(()->a.entityTeleported(id));}
    public static void localPlayerTeleported(){var a=active;if(a!=null&&a.active())a.runObserverWork(a::localPlayerTeleported);}
    public static void enterServerChange(){var a=active;if(a!=null&&a.active())a.runObserverWork(a::enterServerChange);}
    public static void exitServerChange(){var a=active;if(a!=null&&a.active())a.runObserverWork(a::exitServerChange);}
    public static void viewChanged(){var a=active;if(a!=null&&a.active())a.runObserverWork(a::viewChanged);}
}
