package dev.expertpvp.replay.capture.platform;

import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Periodic bounded rescans find existing objects entering the ROI without a new birth callback. */
final class BoundedDiscovery<T> {
    private Iterator<T> cursor;
    private long restarts;
    long restarts(){return restarts;}
    void reset(){cursor=null;}
    int scan(Iterable<T> source,int maximum,BooleanSupplier budget,Consumer<T> observer){
        if(maximum<1||maximum>256)throw new IllegalArgumentException("Discovery scan cap");
        if(cursor==null)cursor=source.iterator();int visited=0;
        while(visited<maximum&&budget.getAsBoolean()){
            T next;
            try{
                if(!cursor.hasNext()){cursor=null;restarts++;break;}
                next=cursor.next();
            }catch(ConcurrentModificationException failure){cursor=null;restarts++;break;}
            visited++;observer.accept(next);
        }
        // Exhaustion restarts only on a later tick, never an unbounded wrap within this scan.
        return visited;
    }
}
