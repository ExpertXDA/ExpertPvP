package dev.expertpvp.replay.independent.p5;

import com.google.gson.*;
import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.storage.*;
import dev.expertpvp.replay.storage.library.*;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

/** Actual owned storage intent + native managed writer. The parent kills only this child process. */
public final class P5ManagedCrashProbe {
    public enum Phase {BEFORE_STORAGE_INTENT,BEFORE_OPEN_JOURNAL,BEFORE_HEADER_WRITE,BEFORE_EPOCH_WRITE,
        BEFORE_FINAL_INDEX_WRITE,BEFORE_FOOTER_WRITE,BEFORE_FORCE_JOURNAL,BEFORE_CLOSE_JOURNAL,
        BEFORE_RENAME_JOURNAL,BEFORE_RENAME_INDEX,BEFORE_MANIFEST_BEGIN,BEFORE_FORCE_MANIFEST_STAGE,
        BEFORE_RENAME_MANIFEST,AFTER_PHYSICAL_BEFORE_CATALOG,AFTER_PUBLISHED_COMMIT}
    public static final UUID RECORDING=new UUID(0x50355f4d414e4147L,1),SOURCE=new UUID(0x50355f534f555243L,2);
    private final Path owned,replays,target,part,indexPart,manifest;private final UUID nonce;private final Phase phase;private int writes;private boolean parked;
    private P5ManagedCrashProbe(Path root,UUID nonce,Phase phase)throws IOException{
        owned=root.toAbsolutePath().normalize();this.nonce=nonce;this.phase=phase;
        var owner=JsonParser.parseString(Files.readString(owned.resolve("qa-owner.json"))).getAsJsonObject();
        if(!owner.get("nonce").getAsString().equals(nonce.toString())||!owner.get("root").getAsString().equals(owned.toString()))throw new IOException("Owned QA nonce/root mismatch");
        replays=owned.resolve("replays");target=replays.resolve("temp").resolve(RECORDING+".eprj");part=target.resolveSibling(RECORDING+".eprj.part");indexPart=target.resolveSibling(RECORDING+".idx.part");manifest=target.resolveSibling(RECORDING+".json");
    }
    public static void main(String[] args)throws Exception{new P5ManagedCrashProbe(Path.of(args[0]),UUID.fromString(args[1]),Phase.valueOf(args[2])).run();throw new AssertionError("Requested managed kill barrier was not reached");}
    private void run()throws Exception{
        var budget=new ByteBudget(EprjLimits.DEFAULT.managedBytes());var service=new ReplayStorageService(replays,budget);
        if(phase==Phase.BEFORE_STORAGE_INTENT)barrier("BEFORE_SERVICE_BEGIN_WRITE",replays,0);
        var permit=service.beginWrite(RECORDING,SOURCE,1024*1024).get(10,TimeUnit.SECONDS);
        if(!permit.path().equals(target))throw new AssertionError("Unexpected managed path");
        String meta="{\"gameVersion\":\"1.21.11\",\"modVersion\":\"0.3.0-alpha.1\",\"formatFeatures\":[\"payload-schema-1\"],\"dictionaryVersion\":1,\"capturePolicy\":\"CLIENT_OBSERVED_BOUNDED\",\"privacyFlags\":{\"recordChat\":false,\"recordTokens\":false,\"recordHiddenInventories\":false,\"uploadTelemetry\":false}}";
        try(var writer=new EprjJournalWriter(target,new Header(RECORDING,0,774,1),EprjLimits.DEFAULT,this::before,budget,permit.createJournalIo())){
            writer.append(new Frame(0,0,FrameType.META,true,new Meta(meta)));writer.append(new Frame(1,1000,FrameType.EPOCH_BEGIN,true,new EventBatch(FrameType.EPOCH_BEGIN,List.of(new TimedEvent(new Stamp(1000,1,1000),new EpochBegin(1,"minecraft:overworld",0,64,0,Reason.MANUAL,null))))));writer.commit(Reason.MANUAL);
        }
        if(phase==Phase.AFTER_PHYSICAL_BEFORE_CATALOG)barrier("AFTER_P1_MANIFEST_BEFORE_CATALOG_READY",manifest,0);
        var publication=service.publishWrite(permit,new ReplayStorageService.ClosedSegment(Reason.MANUAL)).get(10,TimeUnit.SECONDS);if(!publication.completed())throw new AssertionError("Managed publication unconfirmed");
        if(phase==Phase.AFTER_PUBLISHED_COMMIT)barrier("AFTER_CATALOG_READY_RETURN",manifest,0);
    }
    private void before(EprjJournalWriter.Operation operation,Path path)throws IOException{
        boolean journal=path.equals(part);int ordinal=operation==EprjJournalWriter.Operation.WRITE&&journal?++writes:0;boolean stage=path.getFileName().toString().startsWith(manifest.getFileName()+".staging-");
        boolean selected=switch(phase){
            case BEFORE_OPEN_JOURNAL->operation==EprjJournalWriter.Operation.OPEN&&journal;
            case BEFORE_HEADER_WRITE->operation==EprjJournalWriter.Operation.WRITE&&journal&&ordinal==1;
            case BEFORE_EPOCH_WRITE->operation==EprjJournalWriter.Operation.WRITE&&journal&&ordinal==3;
            case BEFORE_FINAL_INDEX_WRITE->operation==EprjJournalWriter.Operation.WRITE&&journal&&ordinal==4;
            case BEFORE_FOOTER_WRITE->operation==EprjJournalWriter.Operation.WRITE&&journal&&ordinal==5;
            case BEFORE_FORCE_JOURNAL->operation==EprjJournalWriter.Operation.FORCE&&journal;
            case BEFORE_CLOSE_JOURNAL->operation==EprjJournalWriter.Operation.CLOSE&&journal;
            case BEFORE_RENAME_JOURNAL->operation==EprjJournalWriter.Operation.RENAME&&journal;
            case BEFORE_RENAME_INDEX->operation==EprjJournalWriter.Operation.RENAME&&path.equals(indexPart);
            case BEFORE_MANIFEST_BEGIN->operation==EprjJournalWriter.Operation.MANIFEST&&path.equals(manifest);
            case BEFORE_FORCE_MANIFEST_STAGE->operation==EprjJournalWriter.Operation.FORCE&&stage;
            case BEFORE_RENAME_MANIFEST->operation==EprjJournalWriter.Operation.RENAME&&stage;
            default->false;
        };if(selected)barrier(operation.name(),path,ordinal);
    }
    private void barrier(String operation,Path path,int ordinal)throws IOException{
        if(parked)throw new IOException("Duplicate managed barrier");parked=true;
        var row=new LinkedHashMap<String,Object>();row.put("nonce",nonce.toString());row.put("pid",ProcessHandle.current().pid());row.put("phase",phase.name());row.put("operation",operation);row.put("path",owned.relativize(path).toString());row.put("journalWriteOrdinal",ordinal);row.put("scope","Actual service owned intent and ManagedJournalIo. BEFORE hooks are not mid-write or power-loss proof.");
        Path pending=owned.resolve("barrier.pending");Files.writeString(pending,new Gson().toJson(row),StandardOpenOption.CREATE_NEW);try(var file=FileChannel.open(pending,StandardOpenOption.WRITE)){file.force(true);}Files.move(pending,owned.resolve("barrier.json"));System.out.println("P5_MANAGED_KILL_BARRIER "+new Gson().toJson(row));System.out.flush();try{new CountDownLatch(1).await();}catch(InterruptedException interrupted){Thread.currentThread().interrupt();throw new IOException("Managed kill barrier interrupted",interrupted);}
    }
}
