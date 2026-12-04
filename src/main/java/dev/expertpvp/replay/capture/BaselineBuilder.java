package dev.expertpvp.replay.capture;

import dev.expertpvp.replay.model.EprjModel.SectionRef;
import dev.expertpvp.replay.storage.*;
import java.util.function.BooleanSupplier;

/** Client-owned cooperative builder. Already copied cells follow successful observer commits until freeze. */
final class BaselineBuilder implements AutoCloseable {
    final SectionRef ref;private final SectionSource source;private final ByteBudget budget;private final Thread owner;
    private ByteBudget.Reservation reservation;private int[] cells;private long[] copied;
    private int cursor,readingIndex=-1,readOverride=-1;private long reads;private boolean cancelled;
    BaselineBuilder(SectionRef ref,SectionSource source,ByteBudget budget,Thread owner){this.ref=ref;this.source=source;this.budget=budget;this.owner=owner;}
    int cursor(){return cursor;}boolean cancelled(){return cancelled;}boolean ready(){return cursor==4096&&!cancelled;}
    long reads(){return reads;}
    private void allocate()throws EprjException{
        if(cells!=null)return;reservation=budget.reserve(4096L*4+512+256);cells=new int[4096];copied=new long[64];
    }
    int copy(int maximum,BooleanSupplier accepting)throws EprjException{
        if(Thread.currentThread()!=owner)throw new IllegalStateException("Live section read outside client owner");
        if(cancelled||!source.current(ref))return 0;allocate();int read=0;
        while(read<maximum&&cursor<4096&&!cancelled&&accepting.getAsBoolean()){
            int index=cursor;readingIndex=index;readOverride=-1;
            reads++;read++;int observed=source.readCell(ref,index);
            if(cancelled)break;
            int value=readOverride>=0?readOverride:observed;
            if(value<0||value>65535)throw new IllegalArgumentException("Source returned invalid block state id");
            cells[index]=value;copied[index>>>6]|=1L<<(index&63);cursor++;readingIndex=-1;
        }
        readingIndex=-1;return read;
    }
    void normalize(int index,int after){
        if(cancelled||cells==null)return;
        if(index==readingIndex)readOverride=after;
        if((copied[index>>>6]&(1L<<(index&63)))!=0)cells[index]=after;
    }
    CaptureCommands.FrozenSection transfer(CaptureAux aux){
        if(cancelled||cells==null||cursor==0)return null;
        int[] owned=cells;cells=null;copied=null;cancelled=true;
        return new CaptureCommands.FrozenSection(ref,owned,aux,cursor==4096);
    }
    @Override public void close(){cancelled=true;cells=null;copied=null;if(reservation!=null){reservation.close();reservation=null;}}
}
