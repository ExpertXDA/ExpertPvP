package dev.expertpvp.replay.render;

/** Pure flat-face light selection. It neither looks up a live world nor manufactures light for missing cells. */
public final class ReplayBlockFaceLight {
    public enum Offset {
        CENTRE(0,0,0,0),DOWN(0,-1,0,1),UP(0,1,0,1),NORTH(0,0,-1,2),SOUTH(0,0,1,2),WEST(-1,0,0,0),EAST(1,0,0,0);
        private final int x,y,z,axis;
        Offset(int x,int y,int z,int axis){this.x=x;this.y=y;this.z=z;this.axis=axis;}
        public int x(){return x;}public int y(){return y;}public int z(){return z;}public int axis(){return axis;}
    }
    private ReplayBlockFaceLight(){}
    /** Cull-side metadata is authoritative. Unculled faces use neighbours only for a flat outer/full-cube plane. */
    public static Offset sample(Offset normal,Offset cullSide,float minimum,float maximum,boolean fullCollisionCube){
        if(normal==null||normal==Offset.CENTRE||cullSide==Offset.CENTRE||!Float.isFinite(minimum)||!Float.isFinite(maximum)||minimum>maximum)throw new IllegalArgumentException("Invalid face plane");
        if(cullSide!=null)return cullSide;
        if(minimum!=maximum)return Offset.CENTRE;
        boolean negative=normal.x()+normal.y()+normal.z()<0;
        boolean outer=negative?minimum<.0001f:maximum>.9999f;
        return outer||fullCollisionCube?normal:Offset.CENTRE;
    }
    /** Caller resolves absent channels through its explicitly flagged preview fallback before packing. */
    public static int packed(int block,int sky,int emission){
        if(block<0||block>15||sky<0||sky>15||emission<0||emission>15)throw new IllegalArgumentException("Unknown/out-of-range recorded light");
        return (Math.max(block,emission)<<4)|(sky<<20);
    }
}
