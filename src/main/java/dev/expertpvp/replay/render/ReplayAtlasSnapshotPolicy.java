package dev.expertpvp.replay.render;

/** Budget immutable copies of the mip levels already baked by Minecraft. */
public final class ReplayAtlasSnapshotPolicy {
    public static final long MAX_BYTES=32L*1024*1024;
    public static final int MAX_ATLASES=2;
    public static final String BLOCKS="minecraft:textures/atlas/blocks.png",ITEMS="minecraft:textures/atlas/items.png";
    public record Plan(int width,int height,int sourceMipLevels,int copiedMipLevels,long bytes){}
    private ReplayAtlasSnapshotPolicy(){}
    public static boolean selected(String key){return key.equals(BLOCKS)||key.equals(ITEMS);}

    /** Extra levels must not take space from another atlas's base level if both bases fit. */
    public static long reserveOtherBase(long available,long baseBytes,long otherBaseBytes){
        return baseBytes<=available&&otherBaseBytes<=available-baseBytes?available-otherBaseBytes:available;
    }
    public static Plan plan(int width,int height,int layers,int sourceMipLevels,boolean rgba8,boolean copySource,long available){
        if(width<1||height<1||layers!=1||sourceMipLevels<1||sourceMipLevels>31||!rgba8||!copySource||available<0||available>MAX_BYTES)
            throw new IllegalArgumentException("Unsupported native atlas snapshot metadata");
        int maxMips=32-Integer.numberOfLeadingZeros(Math.max(width,height));
        if(sourceMipLevels>maxMips)throw new IllegalArgumentException("Native atlas mip count exceeds dimensions");
        long bytes=0;
        int copied=0;
        for(int level=0;level<sourceMipLevels;level++){
            long next=levelBytes(Math.max(1,width>>level),Math.max(1,height>>level));
            if(next>available-bytes)break;
            bytes+=next;
            copied++;
        }
        if(copied==0)throw new IllegalArgumentException("Native atlas base level exceeds snapshot budget");
        return new Plan(width,height,sourceMipLevels,copied,bytes);
    }

    public static long levelBytes(int width,int height){
        if(width<1||height<1)throw new IllegalArgumentException("Native atlas dimensions");
        try{return Math.multiplyExact(Math.multiplyExact((long)width,height),4L);}
        catch(ArithmeticException overflow){throw new IllegalArgumentException("Native atlas size overflow",overflow);}
    }
    public static boolean fits(Plan plan,long alreadyOwned,int existingAtlases){
        if(alreadyOwned<0||alreadyOwned>MAX_BYTES||existingAtlases<0||existingAtlases>MAX_ATLASES)throw new IllegalArgumentException("Atlas accounting");
        return existingAtlases<MAX_ATLASES&&plan.bytes()<=MAX_BYTES-alreadyOwned;
    }
}
