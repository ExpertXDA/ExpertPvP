package dev.expertpvp.modules;

import dev.expertpvp.config.ConfigManager;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.Objects;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** Separate opt-in file. Absent/invalid/future settings never enable either collector. */
public final class ModuleSettingsManager implements AutoCloseable {
    private final Path file;
    private final Consumer<String> errors;
    private ModuleSettings current;
    private ExecutorService writer;
    private volatile String lastError="";
    private boolean closed,futureSchema,protectedFile;
    private volatile boolean needsRecoveryBackup;
    public ModuleSettingsManager(Path directory,Consumer<String> errors){
        file=directory.resolve("modules.json");this.errors=Objects.requireNonNull(errors);current=load();
    }
    public Path file(){return file;}
    public ModuleSettings get(){return copy(current);}
    public ModuleSettings.Effective effective(String profileId){return current.effective(profileId);}
    public String lastError(){return lastError;}
    public boolean writerStarted(){return writer!=null;}
    public static ModuleSettings copy(ModuleSettings value){return ConfigManager.JSON.fromJson(ConfigManager.JSON.toJson(value),ModuleSettings.class);}
    private ModuleSettings load(){
        if(!Files.exists(file,LinkOption.NOFOLLOW_LINKS))return new ModuleSettings();
        try{
            if(!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)||Files.isSymbolicLink(file)||Files.size(file)>ConfigManager.MAX_BYTES){protectedFile=true;throw new IOException("Module settings must be a bounded regular file; original preserved");}
            var object=ConfigManager.readObject(file);
            if(object.has("schemaVersion")&&object.get("schemaVersion").getAsInt()>ModuleSettings.SCHEMA){futureSchema=true;throw new IOException("Unsupported future module settings schema; original preserved");}
            ModuleSettings loaded=ConfigManager.JSON.fromJson(object,ModuleSettings.class);if(loaded==null)throw new IOException("Empty module settings");
            loaded.validate();return loaded;
        }catch(Exception failure){needsRecoveryBackup=!futureSchema&&!protectedFile;fail("Module settings kept OFF: "+failure.getMessage());return new ModuleSettings();}
    }
    public synchronized CompletableFuture<Void> apply(ModuleSettings next){
        if(closed)throw new IllegalStateException("Module settings manager closed");
        if(futureSchema)throw new IllegalStateException("Future module settings preserved; migration required");
        if(protectedFile)throw new IllegalStateException("Unsupported module settings file preserved; explicit file recovery required");
        Objects.requireNonNull(next).validate();ModuleSettings copied=copy(next);String json=ConfigManager.JSON.toJson(copied);
        if(json.getBytes(StandardCharsets.UTF_8).length>ConfigManager.MAX_BYTES)throw new IllegalArgumentException("Module settings exceed 1 MiB");
        current=copied;
        if(writer==null)writer=Executors.newSingleThreadExecutor(task->{Thread thread=new Thread(task,"ExpertPvP module settings writer");thread.setDaemon(true);return thread;});
        return CompletableFuture.runAsync(()->{try{
            if(needsRecoveryBackup&&Files.exists(file,LinkOption.NOFOLLOW_LINKS)){
                Files.copy(file,file.resolveSibling("modules.recovery-"+java.util.UUID.randomUUID()+".json"),LinkOption.NOFOLLOW_LINKS);needsRecoveryBackup=false;
            }
            ConfigManager.atomicWrite(file,json);
        }catch(IOException failure){fail("Could not save module settings: "+failure);throw new CompletionException(failure);}},writer);
    }
    private void fail(String error){lastError=error;errors.accept(error);}
    @Override public synchronized void close(){
        if(closed)return;closed=true;if(writer==null)return;writer.shutdown();
        try{if(!writer.awaitTermination(3,TimeUnit.SECONDS))writer.shutdownNow();}
        catch(InterruptedException failure){Thread.currentThread().interrupt();}
    }
}
