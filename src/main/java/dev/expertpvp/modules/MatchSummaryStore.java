package dev.expertpvp.modules;

import dev.expertpvp.analytics.AnalyticsCollector;
import dev.expertpvp.analytics.AnalyticsModel.*;
import dev.expertpvp.timeline.TimelineStamp;
import dev.expertpvp.replay.storage.ByteBudget;
import dev.expertpvp.replay.storage.EprjException;
import java.io.*;
import java.nio.channels.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

/** Explicit operations only: one lazy bounded stats worker, fixed UUID filenames, no replay dependencies or autowrites. */
public final class MatchSummaryStore implements AutoCloseable {
    public static final long MAX_FILE_BYTES=32L*1024*1024;
    public record StoredSummary(UUID matchId,String fileName,String metricVersion,TimelineStamp start,TimelineStamp end,
                                Outcome outcome,int rounds,int moments,boolean partial,long bytes) { }
    public record CompletedSummary(MatchSummary summary,StoredSummary stored) { }
    public static final class SummaryPage implements AutoCloseable {
        private final List<StoredSummary> entries;private final UUID after;private final boolean more;private final int invalid,ignored;private final ByteBudget.Reservation memory;private boolean closed;
        private SummaryPage(List<StoredSummary> entries,UUID after,boolean more,int invalid,int ignored,ByteBudget.Reservation memory){this.entries=List.copyOf(entries);this.after=after;this.more=more;this.invalid=invalid;this.ignored=ignored;this.memory=memory;}
        public synchronized List<StoredSummary> entries(){if(closed)throw new IllegalStateException("Summary page released");return entries;}
        public UUID after(){return after;}public boolean hasMore(){return more;}public int invalidFiles(){return invalid;}public int ignoredFiles(){return ignored;}
        @Override public synchronized void close(){if(!closed){closed=true;memory.close();}}
    }
    public record Diagnostics(boolean workerStarted,boolean closed,int workerThreads,int pendingJobs,int activeJobs,long completed,long failed,String lastError) { }
    private final Path directory;
    private ThreadPoolExecutor worker;
    private boolean closed;
    private volatile long completed,failed;
    private volatile String lastError="";
    private final AtomicInteger active=new AtomicInteger();
    public MatchSummaryStore(Path directory){this.directory=Objects.requireNonNull(directory).toAbsolutePath().normalize();if(this.directory.getRoot()==null)throw new IllegalArgumentException("Absolute stats directory required");}
    public Path directory(){return directory;}
    public CompletableFuture<StoredSummary> persist(MatchSummary summary){Objects.requireNonNull(summary);return submit(()->write(summary));}
    /** Reduction and IO use this same lazy worker; a root controller needs no second executor. */
    public CompletableFuture<CompletedSummary> persistArchive(Archive archive){Objects.requireNonNull(archive);return submit(()->{
        MatchSummary summary=AnalyticsCollector.regenerate(archive,archive.config().definitions());return new CompletedSummary(summary,write(summary));
    });}
    public CompletableFuture<MatchSummary> load(UUID matchId){Objects.requireNonNull(matchId);return submit(()->read(matchId));}
    /** Explicit library discovery only. Construction/tick polling never enumerate this directory. */
    public CompletableFuture<SummaryPage> discoverPage(UUID after,ByteBudget sharedBudget,BooleanSupplier cancelled){Objects.requireNonNull(sharedBudget);Objects.requireNonNull(cancelled);return submit(()->discover(after,sharedBudget,cancelled));}
    public CompletableFuture<StoredSummaryProjectionReader.ProjectedSummary> loadProjection(UUID source,ByteBudget sharedBudget,BooleanSupplier cancelled){return loadProjection(target(Objects.requireNonNull(source)),source,sharedBudget,cancelled);}
    /** Trusted root composition supplies the fixed leaf in a separately chosen import namespace. */
    public CompletableFuture<StoredSummaryProjectionReader.ProjectedSummary> loadProjection(Path exactFile,UUID expectedSource,ByteBudget sharedBudget,BooleanSupplier cancelled){Objects.requireNonNull(exactFile);Objects.requireNonNull(expectedSource);Objects.requireNonNull(sharedBudget);Objects.requireNonNull(cancelled);return submit(()->new StoredSummaryProjectionReader(sharedBudget).read(exactFile,expectedSource,cancelled));}
    private SummaryPage discover(UUID after,ByteBudget sharedBudget,BooleanSupplier cancelled)throws IOException{
        var memory=sharedBudget.reserve(128L*1024);boolean transferred=false;
        try{if(cancelled.getAsBoolean())throw new IOException("CANCELLED");
            try{secureDirectory(false);}catch(NoSuchFileException absent){var result=new SummaryPage(List.of(),after,false,0,0,memory);transferred=true;return result;}
            Object directoryKey=attributes(directory).fileKey();var candidates=new TreeSet<UUID>();int ignored=0;
            try(var stream=Files.newDirectoryStream(directory)){
                for(Path file:stream){if(cancelled.getAsBoolean())throw new IOException("CANCELLED");String name=file.getFileName().toString();UUID id=null;
                    if(name.length()==48&&name.endsWith(".combat.json"))try{UUID parsed=UUID.fromString(name.substring(0,36));if((parsed+".combat.json").equals(name))id=parsed;}catch(IllegalArgumentException notUuid){/* A foreign leaf is never followed or parsed. */}
                    if(id==null){if(ignored<Integer.MAX_VALUE)ignored++;continue;}if(after!=null&&id.compareTo(after)<=0)continue;
                    try{regular(file);}catch(IOException unsafe){if(ignored<Integer.MAX_VALUE)ignored++;continue;}candidates.add(id);if(candidates.size()>65)candidates.pollLast();
                }
            }
            sameDirectory(directoryKey);boolean more=candidates.size()>64;if(more)candidates.pollLast();var entries=new ArrayList<StoredSummary>();int invalid=0;UUID cursor=after;
            for(UUID id:candidates){if(cancelled.getAsBoolean())throw new IOException("CANCELLED");cursor=id;
                try(var projected=new StoredSummaryProjectionReader(sharedBudget).read(target(id),id,cancelled)){
                    var summary=projected.view();entries.add(new StoredSummary(id,id+".combat.json",summary.metricVersion(),summary.start(),summary.end(),summary.outcome(),summary.rounds().size(),summary.moments().size(),summary.partial(),projected.sourceBytes()));
                }catch(IOException bad){if(cancelled.getAsBoolean()||bad instanceof EprjException typed&&typed.code().equals("MEMORY_LIMIT"))throw bad;invalid++;}
            }
            sameDirectory(directoryKey);var result=new SummaryPage(entries,cursor,more,invalid,ignored,memory);transferred=true;return result;
        }finally{if(!transferred)memory.close();}
    }
    private final class Job<T> implements Runnable {
        private final Callable<T> action;private final CompletableFuture<T> future=new CompletableFuture<>();
        Job(Callable<T> action){this.action=action;}
        public void run(){
            synchronized(MatchSummaryStore.this){if(closed){future.completeExceptionally(new IOException("SUMMARY_STORE_CLOSED"));return;}}
            active.incrementAndGet();try{T result=action.call();completed++;if(!future.complete(result)&&result instanceof AutoCloseable owned)owned.close();}
            catch(Exception failure){failed++;lastError=failure.toString();future.completeExceptionally(failure);}
            finally{active.decrementAndGet();}
        }
    }
    private synchronized <T> CompletableFuture<T> submit(Callable<T> action){
        if(closed)return CompletableFuture.failedFuture(new IOException("SUMMARY_STORE_CLOSED"));
        if(worker==null)worker=new ThreadPoolExecutor(0,1,1,TimeUnit.SECONDS,new ArrayBlockingQueue<>(2),task->{Thread thread=new Thread(task,"ExpertPvP match summary store");thread.setDaemon(true);return thread;},new ThreadPoolExecutor.AbortPolicy());
        Job<T> job=new Job<>(action);try{worker.execute(job);}catch(RejectedExecutionException failure){failed++;lastError="SUMMARY_QUEUE_FULL";job.future.completeExceptionally(new IOException(lastError,failure));}return job.future;
    }
    public synchronized Diagnostics diagnostics(){return new Diagnostics(worker!=null,closed,worker==null?0:worker.getPoolSize(),worker==null?0:worker.getQueue().size(),active.get(),completed,failed,lastError);}
    private Path target(UUID id){Path path=directory.resolve(id.toString()+".combat.json").normalize();if(!path.getParent().equals(directory))throw new IllegalArgumentException("Stats path escaped directory");return path;}
    private StoredSummary write(MatchSummary summary)throws IOException{
        MatchSummaryCodec.validate(summary);secureDirectory(true);Object rootKey=attributes(directory).fileKey();Path destination=target(summary.matchId());
        if(Files.exists(destination,LinkOption.NOFOLLOW_LINKS))throw new FileAlreadyExistsException(destination.toString());
        Path temporary=directory.resolve(summary.matchId()+"."+UUID.randomUUID()+".pending");Object temporaryKey=null;boolean published=false;
        try{
            long bytes;
            try(FileChannel channel=FileChannel.open(temporary,StandardOpenOption.WRITE,StandardOpenOption.CREATE_NEW,LinkOption.NOFOLLOW_LINKS)){
                temporaryKey=attributes(temporary).fileKey();BoundedOutput bounded=new BoundedOutput(Channels.newOutputStream(channel));
                Writer output=new OutputStreamWriter(bounded,StandardCharsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT));
                MatchSummaryCodec.write(summary,output);output.flush();channel.force(true);bytes=bounded.count;
            }
            sameDirectory(rootKey);regular(temporary);if(!Objects.equals(temporaryKey,attributes(temporary).fileKey()))throw new IOException("SUMMARY_PATH_CHANGED");
            // ATOMIC_MOVE may replace an existing destination on some providers. This publication is deliberately non-replacing.
            Files.move(temporary,destination);published=true;sameDirectory(rootKey);regular(destination);
            return new StoredSummary(summary.matchId(),destination.getFileName().toString(),summary.metricVersion(),summary.start(),summary.end(),summary.outcome(),summary.rounds().size(),summary.moments().size(),summary.partial(),bytes);
        }finally{
            if(!published&&temporaryKey!=null){try{sameDirectory(rootKey);regular(temporary);if(Objects.equals(temporaryKey,attributes(temporary).fileKey()))Files.deleteIfExists(temporary);}catch(IOException ignored){/* Preserve an uncertain path; never delete through a changed parent. */}}
        }
    }
    private MatchSummary read(UUID id)throws IOException{
        secureDirectory(false);Object rootKey=attributes(directory).fileKey();Path file=target(id);BasicFileAttributes before=regular(file);
        if(before.size()>MAX_FILE_BYTES)throw new IOException("SUMMARY_FILE_LIMIT");
        MatchSummary summary;
        try(FileChannel channel=FileChannel.open(file,StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS)){
            if(channel.size()>MAX_FILE_BYTES)throw new IOException("SUMMARY_FILE_LIMIT");
            Reader input=new InputStreamReader(new BoundedInput(Channels.newInputStream(channel)),StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT));
            summary=MatchSummaryCodec.read(input);
        }
        sameDirectory(rootKey);BasicFileAttributes after=regular(file);if(before.size()!=after.size()||!Objects.equals(before.fileKey(),after.fileKey()))throw new IOException("SUMMARY_PATH_CHANGED");
        if(!summary.matchId().equals(id))throw new IOException("SUMMARY_FILENAME_ID_MISMATCH");return summary;
    }
    private static BasicFileAttributes attributes(Path path)throws IOException{return Files.readAttributes(path,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);}
    private static BasicFileAttributes regular(Path file)throws IOException{
        BasicFileAttributes attributes=attributes(file);if(!attributes.isRegularFile()||attributes.isSymbolicLink()||attributes.isOther()||!file.toRealPath().equals(file.toRealPath(LinkOption.NOFOLLOW_LINKS)))throw new IOException("SUMMARY_UNSAFE_FILE");return attributes;
    }
    private void secureDirectory(boolean create)throws IOException{
        Path part=directory.getRoot();
        for(Path component:directory){part=part.resolve(component);if(!Files.exists(part,LinkOption.NOFOLLOW_LINKS)){
                if(!create)throw new NoSuchFileException(part.toString());try{Files.createDirectory(part);}catch(FileAlreadyExistsException race){/* Validate the winner below. */}}
            BasicFileAttributes attributes=attributes(part);if(!attributes.isDirectory()||attributes.isSymbolicLink()||attributes.isOther()||!part.toRealPath().equals(part.toRealPath(LinkOption.NOFOLLOW_LINKS)))throw new IOException("SUMMARY_UNSAFE_DIRECTORY");
        }
    }
    private void sameDirectory(Object expectedKey)throws IOException{secureDirectory(false);if(!Objects.equals(expectedKey,attributes(directory).fileKey()))throw new IOException("SUMMARY_PATH_CHANGED");}
    private static final class BoundedOutput extends FilterOutputStream {
        long count;BoundedOutput(OutputStream stream){super(stream);}
        private void reserve(int length)throws IOException{if(length<0||length>MAX_FILE_BYTES-count)throw new IOException("SUMMARY_FILE_LIMIT");count+=length;}
        @Override public void write(int value)throws IOException{reserve(1);out.write(value);}
        @Override public void write(byte[] buffer,int offset,int length)throws IOException{reserve(length);out.write(buffer,offset,length);}
    }
    private static final class BoundedInput extends FilterInputStream {
        long count;BoundedInput(InputStream stream){super(stream);}
        private void used(int amount)throws IOException{if(amount>0){count+=amount;if(count>MAX_FILE_BYTES)throw new IOException("SUMMARY_FILE_LIMIT");}}
        @Override public int read()throws IOException{int value=in.read();if(value>=0)used(1);return value;}
        @Override public int read(byte[] buffer,int offset,int length)throws IOException{int count=in.read(buffer,offset,length);used(count);return count;}
    }
    /** No implicit save, directory creation or client-thread wait. Queued operations receive explicit closed failures. */
    @Override public synchronized void close(){
        if(closed)return;closed=true;if(worker==null)return;
        for(Runnable pending:worker.getQueue().toArray(Runnable[]::new))if(worker.getQueue().remove(pending)&&pending instanceof MatchSummaryStore.Job<?> job)job.future.completeExceptionally(new IOException("SUMMARY_STORE_CLOSED"));
        worker.shutdown();
    }
}
