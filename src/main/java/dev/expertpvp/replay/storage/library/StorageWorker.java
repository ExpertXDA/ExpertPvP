package dev.expertpvp.replay.storage.library;

import java.io.IOException;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicBoolean;

/** One lazy worker; bounded UI admission and a separate non-droppable, coalesced lease retirement path. */
final class StorageWorker implements AutoCloseable {
    private final AtomicInteger admitted=new AtomicInteger();
    private final ConcurrentLinkedQueue<Runnable> retirements=new ConcurrentLinkedQueue<>();
    private final AtomicBoolean retirementWake=new AtomicBoolean();
    private ThreadPoolExecutor executor;
    private boolean stopping;
    private int leases;
    private long completed,failed;
    record Diagnostics(boolean started,boolean stopping,int queued,int active,int leases,int retirements,long completed,long failed) { }
    private synchronized ThreadPoolExecutor executor() {
        if(executor==null) {
            executor=new ThreadPoolExecutor(0,1,1,TimeUnit.SECONDS,new LinkedBlockingQueue<>(),task->{
                Thread thread=new Thread(task,"ExpertPvP replay storage");thread.setDaemon(true);return thread;
            });
        }
        return executor;
    }
    synchronized <T> CompletableFuture<T> submit(Callable<T> action) {
        if(stopping)return CompletableFuture.failedFuture(new IOException("STORAGE_CLOSED"));
        if(admitted.get()>=3)return CompletableFuture.failedFuture(new IOException("STORAGE_QUEUE_FULL"));
        admitted.incrementAndGet();var result=new CompletableFuture<T>();
        executor().execute(()->{
            drain();
            try {
                synchronized(this) { if(stopping)throw new IOException("STORAGE_CLOSED"); }
                if(!result.isCancelled()) { result.complete(action.call());synchronized(this){completed++;} }
            }
            catch(Exception failure) { synchronized(this){failed++;}result.completeExceptionally(failure); }
            finally { admitted.decrementAndGet();drain();shutdownIfIdle(); }
        });
        return result;
    }
    synchronized void leaseAcquired() {
        if(leases>=512)throw new IllegalStateException("Storage permit admission cap512");
        leases++;
    }
    void retire(Runnable action) {
        // Each issued permit has an atomic close bit: at most one queued action per live permit.
        synchronized(this) {
            if(executor==null||leases==0)throw new IllegalStateException("Retirement without an issued storage permit");
            retirements.add(action);
            wakeRetirements();
        }
    }
    private void wakeRetirements() {
        if(retirementWake.compareAndSet(false,true))executor.execute(()->{
            try { drain(); }
            finally {
                synchronized(this) {
                    retirementWake.set(false);
                    if(!retirements.isEmpty())wakeRetirements();
                    shutdownIfIdle();
                }
            }
        });
    }
    private void drain() { for(Runnable action;(action=retirements.poll())!=null;)try{action.run();}catch(RuntimeException failure){synchronized(this){failed++;}} }
    synchronized void leaseReleased() { if(--leases<0)throw new IllegalStateException("Storage lease underflow"); }
    synchronized Diagnostics diagnostics() { return new Diagnostics(executor!=null,stopping,Math.max(0,admitted.get()-(executor==null?0:executor.getActiveCount())),executor==null?0:executor.getActiveCount(),leases,retirements.size(),completed,failed); }
    private synchronized void shutdownIfIdle() { if(stopping&&leases==0&&admitted.get()==0&&retirements.isEmpty()&&executor!=null)executor.shutdown(); }
    @Override public synchronized void close() { stopping=true;shutdownIfIdle(); }
}
