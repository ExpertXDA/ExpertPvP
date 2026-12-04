package dev.expertpvp.replay.render.resources;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/** Pure invalidation barrier; cleanup failures never prevent another owned viewer from closing. */
public final class ReplayReloadLifecycle {
    private final AtomicLong generation=new AtomicLong(1);
    private final List<Runnable> closeViews;
    private final Consumer<RuntimeException> failures;
    private long closeFailures;
    public ReplayReloadLifecycle(List<Runnable> closeViews,Consumer<RuntimeException> failures){
        if(closeViews.size()>8)throw new IllegalArgumentException("Owned reload listener cap8");
        this.closeViews=List.copyOf(closeViews);this.failures=Objects.requireNonNull(failures);
    }
    public long generation(){return generation.get();}
    /** Safe before scheduling client-owned cleanup, including a foreign caller's reload request. */
    public long invalidate(){return generation.incrementAndGet();}
    /** Client/render owner only; no worker, IO, native reload call or result modification. */
    public void closeViews(){
        for(Runnable close:closeViews)try{close.run();}catch(RuntimeException failure){
            closeFailures++;try{failures.accept(failure);}catch(RuntimeException ignored){/* Native reload must remain untouched even if reporting fails. */}
        }
    }
    public long closeFailures(){return closeFailures;}
}
