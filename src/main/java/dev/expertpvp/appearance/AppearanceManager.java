package dev.expertpvp.appearance;

import dev.expertpvp.config.ConfigManager;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.Objects;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** Missing prefs allocate no writer/file. At most one running + one queued write. */
public final class AppearanceManager implements AutoCloseable {
    private final Path file;private final Consumer<String> errors;private AppearanceState current=AppearanceState.defaults();private ThreadPoolExecutor writer;private boolean closed,protectedFile,recovery;private volatile String lastError="";
    public AppearanceManager(Path directory,Consumer<String> errors){file=directory.resolve("appearance.json");this.errors=Objects.requireNonNull(errors);load();}
    public Path file(){return file;}public synchronized AppearanceState get(){return current;}public synchronized boolean writerStarted(){return writer!=null;}public String lastError(){return lastError;}
    private void load(){if(!Files.exists(file,LinkOption.NOFOLLOW_LINKS))return;try{if(Files.isSymbolicLink(file)||!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)||Files.size(file)>AppearanceCodec.MAX_BYTES){protectedFile=true;throw new IOException("Файл оформления сохранён для ручного восстановления");}String text=Files.readString(file,StandardCharsets.UTF_8);try{current=AppearanceCodec.decode(text);}catch(IllegalArgumentException failure){protectedFile=text.matches("(?s).*\"schemaVersion\"\\s*:\\s*([2-9]|[1-9][0-9]+).*?");recovery=!protectedFile;throw failure;}}catch(Exception failure){fail("Не удалось загрузить оформление: "+failure.getMessage());}}
    public synchronized CompletableFuture<Void> apply(AppearanceState value){if(closed)throw new IllegalStateException("Appearance preferences closed");if(protectedFile)throw new IllegalStateException("Существующий файл оформления защищён от перезаписи");String encoded=AppearanceCodec.encode(value);if(writer==null){writer=new ThreadPoolExecutor(1,1,0,TimeUnit.MILLISECONDS,new ArrayBlockingQueue<>(1),r->{var t=new Thread(r,"ExpertPvP appearance writer");t.setDaemon(true);return t;},new ThreadPoolExecutor.AbortPolicy());}var completion=new CompletableFuture<Void>();try{writer.execute(()->{try{if(recovery&&Files.exists(file,LinkOption.NOFOLLOW_LINKS)){Files.copy(file,file.resolveSibling("appearance.recovery-"+java.util.UUID.randomUUID()+".json"),LinkOption.NOFOLLOW_LINKS);recovery=false;}ConfigManager.atomicWrite(file,encoded);completion.complete(null);}catch(Exception failure){fail("Не удалось сохранить оформление: "+failure.getMessage());completion.completeExceptionally(failure);}});current=value;}catch(RejectedExecutionException failure){completion.completeExceptionally(new IllegalStateException("Сохранение оформления ещё выполняется",failure));}return completion;}
    private void fail(String message){lastError=message;try{errors.accept(message);}catch(RuntimeException ignored){}}
    @Override public synchronized void close(){if(closed)return;closed=true;if(writer!=null)writer.shutdown();}
    public synchronized CompletableFuture<Void> flush(){if(writer==null)return CompletableFuture.completedFuture(null);var completion=new CompletableFuture<Void>();try{writer.execute(()->completion.complete(null));}catch(RejectedExecutionException failure){completion.completeExceptionally(failure);}return completion;}
}
