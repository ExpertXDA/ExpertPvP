package dev.expertpvp.replay.render;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Owner-thread close group. Failed handles remain owned; successful handles are never closed twice. */
public final class ReplayResourceRetirement {
    public static final int MAX_HANDLES=16,MAX_ATTEMPTS=3;
    public record Handle(String name,AutoCloseable release){public Handle{Objects.requireNonNull(name);Objects.requireNonNull(release);}}
    public record Status(int attempts,int remaining,boolean complete,boolean retryExhausted,List<String> pending,Exception firstFailure){public Status{pending=List.copyOf(pending);}}
    private final List<Handle> handles;
    private final boolean[] released;
    private int attempts;
    private Exception failure;
    public ReplayResourceRetirement(List<Handle> handles){if(handles.size()>MAX_HANDLES)throw new IllegalArgumentException("Retirement handle cap");this.handles=List.copyOf(handles);released=new boolean[handles.size()];}
    /** Caller waits for its fence before the first attempt. Later attempts touch only failed handles. */
    public boolean attempt(){
        if(status().complete())return true;if(attempts>=MAX_ATTEMPTS)return false;attempts++;
        for(int i=0;i<handles.size();i++)if(!released[i]){
            try{handles.get(i).release().close();released[i]=true;}
            catch(Exception ex){if(failure==null)failure=ex;else if(failure!=ex)failure.addSuppressed(ex);}
        }
        return status().complete();
    }
    public Status status(){List<String> pending=new ArrayList<>();for(int i=0;i<handles.size();i++)if(!released[i])pending.add(handles.get(i).name());return new Status(attempts,pending.size(),pending.isEmpty(),attempts>=MAX_ATTEMPTS&&!pending.isEmpty(),pending,failure);}
}
