package dev.expertpvp.replay.playback;

import java.util.Optional;

/** Reader jobs publish only against their captured seek generation; close invalidates every pending job. */
public final class GenerationPublication<T> implements AutoCloseable {
    public record Published<T>(long generation,T value){}
    private long generation;
    private boolean closed;
    private Published<T> published;
    public synchronized long begin(){
        if(closed)throw new IllegalStateException("Playback is closed");
        if(generation==Long.MAX_VALUE)throw new IllegalStateException("Seek generation exhausted");
        return ++generation;
    }
    public synchronized boolean publish(long token,T immutableScene){
        if(immutableScene==null)throw new IllegalArgumentException("Null scene");
        if(closed||token!=generation)return false;
        published=new Published<>(token,immutableScene);return true;
    }
    public synchronized Optional<Published<T>> current(){return Optional.ofNullable(published);}
    public synchronized long generation(){return generation;}
    public synchronized boolean closed(){return closed;}
    @Override public synchronized void close(){
        if(closed)return;closed=true;published=null;
        if(generation<Long.MAX_VALUE)generation++;
    }
}
