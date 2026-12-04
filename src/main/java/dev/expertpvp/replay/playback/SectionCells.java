package dev.expertpvp.replay.playback;

import java.security.MessageDigest;
import java.util.Arrays;

/** Immutable COW global-state cells; zero is UNKNOWN, one is known AIR. */
public final class SectionCells {
    public static final int COUNT=4096,KNOWN_MASK_BYTES=512,MANAGED_BYTES=COUNT*Integer.BYTES;
    private static final SectionCells UNKNOWN=new SectionCells(new int[COUNT]);
    private final int[] states;
    private SectionCells(int[] ownedStates){states=ownedStates;}
    public static SectionCells unknown(){return UNKNOWN;}
    public static SectionCells filled(int stateId){
        checkId(stateId);if(stateId==0)return UNKNOWN;
        int[] states=new int[COUNT];Arrays.fill(states,stateId);return new SectionCells(states);
    }
    public static SectionCells copyOf(int[] globalStateIds){
        if(globalStateIds.length!=COUNT)throw new IllegalArgumentException("Section is not 16x16x16");
        int[] copy=globalStateIds.clone();for(int state:copy)checkId(state);return new SectionCells(copy);
    }
    public static SectionCells unpack(int[] palette,int bitsPerEntry,byte[] packed,byte[] knownMask){
        if(palette.length<1||palette.length>COUNT)throw new IllegalArgumentException("Invalid section palette");
        int expectedBits=palette.length==1?0:32-Integer.numberOfLeadingZeros(palette.length-1);
        if(bitsPerEntry!=expectedBits||bitsPerEntry>12)throw new IllegalArgumentException("Invalid section bit width");
        int expectedBytes=(COUNT*bitsPerEntry+7)/8;
        if(packed.length!=expectedBytes||knownMask.length!=KNOWN_MASK_BYTES)throw new IllegalArgumentException("Invalid packed section size");
        for(int state:palette)checkId(state);
        int[] states=new int[COUNT];
        for(int i=0;i<COUNT;i++){
            int local=0;
            if(bitsPerEntry>0){
                int bit=i*bitsPerEntry,offset=bit>>>3,shift=bit&7;
                int word=packed[offset]&255;
                if(offset+1<packed.length)word|=(packed[offset+1]&255)<<8;
                if(offset+2<packed.length)word|=(packed[offset+2]&255)<<16;
                local=(word>>>shift)&((1<<bitsPerEntry)-1);
            }
            if(local>=palette.length)throw new IllegalArgumentException("Palette index outside palette");
            int state=palette[local];boolean known=(knownMask[i>>>3]&(1<<(i&7)))!=0;
            if(known==(state==0))throw new IllegalArgumentException("Known mask disagrees with UNKNOWN state");
            states[i]=state;
        }
        return new SectionCells(states);
    }
    public int stateAt(int index){checkIndex(index);return states[index];}
    public boolean knownAt(int index){return stateAt(index)!=0;}
    public SectionCells change(int index,int expectedBefore,int after){
        Editor editor=edit();editor.change(index,expectedBefore,after);return editor.finish();
    }
    Editor edit(){return new Editor(this);}
    static final class Editor {
        private final SectionCells source;
        private int[] edited;
        private boolean finished;
        private Editor(SectionCells source){this.source=source;}
        int stateAt(int index){requireOpen();checkIndex(index);return edited==null?source.states[index]:edited[index];}
        void change(int index,int expectedBefore,int after){
            requireOpen();checkIndex(index);checkId(expectedBefore);checkId(after);
            int current=edited==null?source.states[index]:edited[index];
            if(current!=expectedBefore)throw new IllegalArgumentException("Block before-state disagrees with materialized scene");
            if(current==after)return;
            if(edited==null)edited=source.states.clone();
            edited[index]=after;
        }
        SectionCells finish(){requireOpen();finished=true;return edited==null?source:new SectionCells(edited);}
        private void requireOpen(){if(finished)throw new IllegalStateException("Section cell editor is already published");}
    }
    public int[] copyStateIds(){return states.clone();}
    public byte[] knownMask(){
        byte[] mask=new byte[KNOWN_MASK_BYTES];
        for(int i=0;i<COUNT;i++)if(states[i]!=0)mask[i>>>3]|=(byte)(1<<(i&7));
        return mask;
    }
    void updateDigest(MessageDigest digest){for(int state:states){digest.update((byte)state);digest.update((byte)(state>>>8));}}
    private static void checkId(int state){if(state<0||state>65535)throw new IllegalArgumentException("State id outside u16");}
    private static void checkIndex(int index){if(index<0||index>=COUNT)throw new IllegalArgumentException("Cell outside section");}
    @Override public boolean equals(Object value){return value instanceof SectionCells other&&Arrays.equals(states,other.states);}
    @Override public int hashCode(){return Arrays.hashCode(states);}
}
