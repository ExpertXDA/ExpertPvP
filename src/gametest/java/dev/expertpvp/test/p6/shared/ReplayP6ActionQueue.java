package dev.expertpvp.test.p6.shared;

/** Fixed primitive SPSC mailbox. Producer never waits and a full mailbox is an explicit admission failure. */
public final class ReplayP6ActionQueue {
    public static final class Cursor {public long scheduledTick;public int ordinal;public int button,action;public boolean measured;}
    private final long[] ticks;private final int[] ordinals;private final byte[] buttons,actions,measured;
    private final int mask;private volatile long read,write;private volatile int peak;
    public ReplayP6ActionQueue(int capacity){if(capacity<2||capacity>16384||Integer.bitCount(capacity)!=1)throw new IllegalArgumentException("Power-of-two action queue capacity 2..16384");ticks=new long[capacity];ordinals=new int[capacity];buttons=new byte[capacity];actions=new byte[capacity];measured=new byte[capacity];mask=capacity-1;}
    public boolean offer(long tick,int ordinal,int button,int action,boolean inMeasurement){
        if(tick<0||ordinal<0||button<0||button>1||action<0||action>1)throw new IllegalArgumentException("Native action fields");
        long next=write;long occupied=next-read;if(occupied==ticks.length)return false;int slot=(int)next&mask;
        ticks[slot]=tick;ordinals[slot]=ordinal;buttons[slot]=(byte)button;actions[slot]=(byte)action;measured[slot]=(byte)(inMeasurement?1:0);write=next+1;peak=Math.max(peak,(int)occupied+1);return true;
    }
    public boolean poll(Cursor into){long next=read;if(next==write)return false;int slot=(int)next&mask;into.scheduledTick=ticks[slot];into.ordinal=ordinals[slot];into.button=buttons[slot];into.action=actions[slot];into.measured=measured[slot]!=0;read=next+1;return true;}
    public int size(){long current=read;return (int)(write-current);}
    public int peak(){return peak;}
    public long arrayBytes(){return (long)ticks.length*(Long.BYTES+Integer.BYTES+3*Byte.BYTES);}
}
