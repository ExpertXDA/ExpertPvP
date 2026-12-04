package dev.expertpvp.duel;

import dev.expertpvp.config.*;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** Server detection profiles are independent of visual HUD presets. */
public final class DuelWorkspace implements AutoCloseable {
    public static final long MAX_RECORD_BYTES=2_097_152;
    private final Path directory,file,recordings;
    private final Consumer<String> errors;
    private final ExecutorService writer=Executors.newSingleThreadExecutor(r->{var t=new Thread(r,"ExpertPvP recordings");t.setDaemon(true);return t;});
    private DuelProfiles config;
    private volatile String error="";
    public DuelWorkspace(Path directory,ClientConfig legacy,Consumer<String> errors){
        this.directory=directory;file=directory.resolve("duel-servers.json");recordings=directory.resolve("recordings");this.errors=errors;
        try{
            Files.createDirectories(recordings);
            if(Files.exists(file)){
                config=ConfigManager.JSON.fromJson(ConfigManager.readObject(file),DuelProfiles.class);int sourceSchema=config.schemaVersion;config.validate();
                if(config.upgradeBuiltins(legacy)||sourceSchema<DuelProfiles.SCHEMA)apply(config);
            }
            else{config=DuelProfiles.defaults(legacy);writeProfiles(config);}
        }catch(Exception ex){
            error=ex.getMessage();errors.accept("Duel profiles: "+error);config=DuelProfiles.defaults(legacy);
        }
    }
    public DuelProfiles config(){return config;}
    public String error(){return error;}
    public static DuelProfiles copy(DuelProfiles data){return ConfigManager.JSON.fromJson(ConfigManager.JSON.toJson(data),DuelProfiles.class);}
    public static DuelRecording copy(DuelRecording data){return ConfigManager.JSON.fromJson(ConfigManager.JSON.toJson(data),DuelRecording.class);}
    private void writeProfiles(DuelProfiles next)throws IOException{
        String json=ConfigManager.JSON.toJson(next);
        if(json.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>ConfigManager.MAX_BYTES)throw new IOException("profiles_limit");
        ConfigManager.atomicWrite(file,json);
    }
    public void apply(DuelProfiles next)throws IOException{
        next=copy(next);next.validate();if(config!=null)next.advanceVersions(config);
        if(Files.exists(file)){
            try{
                var root=ConfigManager.readObject(file);
                if(root.has("schemaVersion")&&root.get("schemaVersion").getAsInt()>DuelProfiles.SCHEMA)throw new IOException("Unsupported duel profile schema");
            }catch(IOException ex){if(ex.getMessage().startsWith("Unsupported"))throw ex;}
            Path backups=directory.resolve("backups");Files.createDirectories(backups);
            Files.copy(file,backups.resolve("duel-servers."+UUID.randomUUID()+".json"));
        }
        writeProfiles(next);config=next;error="";
    }
    public void saveRecording(DuelRecording data){
        var snapshot=copy(data);snapshot.validate();
        String json=ConfigManager.JSON.toJson(snapshot);
        if(json.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>MAX_RECORD_BYTES)throw new IllegalArgumentException("record_too_large");
        writer.submit(()->{
            try{ConfigManager.atomicWrite(recordings.resolve(snapshot.id+".json"),json);}
            catch(Exception ex){error=ex.getMessage();errors.accept("Recording save: "+error);}
        });
    }
    public List<Path> recordings()throws IOException{
        try(var paths=Files.list(recordings)){
            return paths.filter(p->p.getFileName().toString().matches("[A-Za-z0-9_-]{1,64}\\.json"))
                    .sorted(Comparator.comparingLong((Path p)->{try{return Files.getLastModifiedTime(p).toMillis();}catch(IOException ex){return 0;}}).reversed()).limit(24).toList();
        }
    }
    public DuelRecording loadRecording(Path path)throws IOException{
        if(!path.toAbsolutePath().normalize().getParent().equals(recordings.toAbsolutePath().normalize())||Files.isSymbolicLink(path))throw new IOException("Invalid recording path");
        if(Files.size(path)>MAX_RECORD_BYTES)throw new IOException("Recording exceeds 2 MiB");
        try{var value=ConfigManager.JSON.fromJson(Files.readString(path),DuelRecording.class);value.validate();return value;}
        catch(RuntimeException ex){throw new IOException("Invalid recording",ex);}
    }
    public void exportProfile(ServerDuelProfile profile)throws IOException{
        profile.validate();var single=new DuelProfiles();single.servers.add(profile);
        ConfigManager.atomicWrite(directory.resolve("exports/duel-"+profile.id+".json"),ConfigManager.JSON.toJson(single));
    }
    public List<ServerDuelProfile> importProfiles(Path path)throws IOException{
        try{var data=ConfigManager.JSON.fromJson(ConfigManager.readObject(path),DuelProfiles.class);data.validate();return data.servers;}
        catch(RuntimeException ex){throw new IOException("Invalid server profile",ex);}
    }
    @Override public void close(){
        writer.shutdown();try{if(!writer.awaitTermination(3,TimeUnit.SECONDS))errors.accept("Recording writer still stopping");}
        catch(InterruptedException ex){Thread.currentThread().interrupt();}
    }
}
