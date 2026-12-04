package dev.expertpvp.replay.playback;

/** Pure EPRJ v1 spatial rules. No Minecraft objects or clocks are involved. */
public final class ReplayMath {
    public static final int POSITION_UNITS=4096;
    private ReplayMath(){}
    public static int quantizePosition(double worldPosition,long originBlocks){
        requireFinite(worldPosition);
        double units=(worldPosition-originBlocks)*POSITION_UNITS;
        if(!Double.isFinite(units)||units<Integer.MIN_VALUE-.5||units>=Integer.MAX_VALUE+.5)
            throw new IllegalArgumentException("Position needs a new origin or absolute event");
        long rounded=Math.round(units);
        if(rounded<Integer.MIN_VALUE||rounded>Integer.MAX_VALUE)throw new IllegalArgumentException("Position overflow");
        return (int)rounded;
    }
    public static double position(int relativeUnits,long originBlocks){return originBlocks+relativeUnits/(double)POSITION_UNITS;}
    public static int yawUnits(double degrees){
        requireFinite(degrees);
        return Math.floorMod((int)Math.round((degrees%360)*65536/360),65536);
    }
    public static double yawDegrees(int unsignedUnits){
        if(unsignedUnits<0||unsignedUnits>65535)throw new IllegalArgumentException("Yaw outside u16");
        return unsignedUnits*360.0/65536;
    }
    public static short pitchUnits(double degrees){
        requireFinite(degrees);
        if(degrees< -90||degrees>90)throw new IllegalArgumentException("Pitch outside -90..90");
        return (short)Math.round(degrees*32767/90);
    }
    public static double pitchDegrees(int signedUnits){
        if(signedUnits< -32767||signedUnits>32767)throw new IllegalArgumentException("Invalid pitch encoding");
        return signedUnits*90.0/32767;
    }
    public static double interpolateYaw(double from,double to,double fraction){
        requireFinite(from);requireFinite(to);requireFraction(fraction);
        double a=wrapDegrees(from),delta=wrapDegrees(to)-a;
        if(delta>180)delta-=360;if(delta< -180)delta+=360;
        // The exact antipodal tie is deterministic in both directions.
        if(delta== -180)delta=180;
        return wrapDegrees(a+delta*fraction);
    }
    public static double interpolate(double from,double to,double fraction){
        requireFinite(from);requireFinite(to);requireFraction(fraction);
        // Convex combination avoids overflowing the subtraction for opposite finite extremes.
        double value=from*(1-fraction)+to*fraction;requireFinite(value);return value;
    }
    public static double wrapDegrees(double value){
        requireFinite(value);double wrapped=value%360;return wrapped<0?wrapped+360:wrapped;
    }
    public static void requireFinite(double value){if(!Double.isFinite(value))throw new IllegalArgumentException("Nonfinite spatial value");}
    private static void requireFraction(double value){if(!Double.isFinite(value)||value<0||value>1)throw new IllegalArgumentException("Interpolation fraction outside 0..1");}
}
