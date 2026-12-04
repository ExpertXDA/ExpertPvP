package dev.expertpvp.replay.independent.p5;

import com.google.gson.Gson;
import com.google.gson.JsonParser;
import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.storage.*;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.concurrent.CountDownLatch;

/** Owned child fixture. Its intent marker is QA scaffolding, never a production storage intent/catalog proof. */
public final class P5WriterCrashProbe {
    public enum Phase {
        BEFORE_OPEN_JOURNAL, BEFORE_HEADER_WRITE, BEFORE_EPOCH_WRITE, BEFORE_FINAL_INDEX_WRITE,
        BEFORE_FOOTER_WRITE, BEFORE_FORCE_JOURNAL, BEFORE_CLOSE_JOURNAL,
        BEFORE_RENAME_JOURNAL, BEFORE_RENAME_INDEX, BEFORE_MANIFEST_BEGIN,
        BEFORE_FORCE_MANIFEST_STAGE, BEFORE_RENAME_MANIFEST, AFTER_PUBLISHED_COMMIT
    }
    public static final UUID RECORDING=new UUID(0x50355f4348494c44L,1);
    private static final Gson JSON=new Gson();
    private static final String META="{\"gameVersion\":\"1.21.11\",\"modVersion\":\"0.3.0-alpha.1\",\"formatFeatures\":[\"payload-schema-1\"],\"dictionaryVersion\":1,\"capturePolicy\":\"CLIENT_OBSERVED_BOUNDED\",\"privacyFlags\":{\"recordChat\":false,\"recordTokens\":false,\"recordHiddenInventories\":false,\"uploadTelemetry\":false}}";
    private final Path root,target,part,indexPart,manifest;
    private final UUID nonce;
    private final Phase phase;
    private int journalWrites;
    private boolean barrierPublished;

    private P5WriterCrashProbe(Path root,UUID nonce,Phase phase)throws IOException{
        this.root=root.toAbsolutePath().normalize();this.nonce=nonce;this.phase=phase;
        var attributes=Files.readAttributes(this.root,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
        if(!attributes.isDirectory()||attributes.isSymbolicLink()||attributes.isOther())throw new IOException("Owned ordinary QA directory required");
        Path marker=this.root.resolve("qa-owner.json");
        var owner=JsonParser.parseString(Files.readString(marker)).getAsJsonObject();
        if(!owner.get("nonce").getAsString().equals(nonce.toString())||!owner.get("root").getAsString().equals(this.root.toString()))throw new IOException("Parent ownership marker mismatch");
        target=this.root.resolve(RECORDING+".eprj");part=target.resolveSibling(target.getFileName()+".part");
        indexPart=this.root.resolve(RECORDING+".idx.part");manifest=this.root.resolve(RECORDING+".json");
    }

    public static void main(String[] args)throws Exception{
        if(args.length!=3)throw new IllegalArgumentException("OwnedRoot, nonce and exact phase required");
        var fixture=new P5WriterCrashProbe(Path.of(args[0]),UUID.fromString(args[1]),Phase.valueOf(args[2]));
        fixture.run();throw new AssertionError("Requested child-kill barrier was never reached");
    }

    private void run()throws Exception{
        // Durable marker proves the harness fixture ownership only. Facade integration must create its real owned intent.
        Path intent=root.resolve("qa-fixture-intent.json");
        Files.writeString(intent,JSON.toJson(Map.of("kind","QA_FIXTURE_NOT_PRODUCTION_STORAGE_INTENT","nonce",nonce.toString(),"recording",RECORDING.toString())),StandardOpenOption.CREATE_NEW);
        try(var channel=FileChannel.open(intent,StandardOpenOption.WRITE)){channel.force(true);}
        try(var writer=new EprjJournalWriter(target,new Header(RECORDING,0,774,1),EprjLimits.DEFAULT,this::before)){
            writer.append(new Frame(0,0,FrameType.META,true,new Meta(META)));
            var epoch=new TimedEvent(new Stamp(1000,1,1000),new EpochBegin(1,"minecraft:overworld",0,64,0,Reason.MANUAL,null));
            writer.append(new Frame(1,1000,FrameType.EPOCH_BEGIN,true,new EventBatch(FrameType.EPOCH_BEGIN,List.of(epoch))));
            writer.commit(Reason.MANUAL);
            if(phase==Phase.AFTER_PUBLISHED_COMMIT)barrier("AFTER_COMMIT_RETURN",manifest,0);
        }
    }

    private void before(EprjJournalWriter.Operation operation,Path path)throws IOException{
        boolean journal=path.equals(part);int ordinal=operation==EprjJournalWriter.Operation.WRITE&&journal?++journalWrites:0;
        boolean stage=path.getFileName().toString().startsWith(manifest.getFileName()+".staging-");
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
            case AFTER_PUBLISHED_COMMIT->false;
        };
        if(selected)barrier(operation.name(),path,ordinal);
    }

    private void barrier(String operation,Path path,int ordinal)throws IOException{
        if(barrierPublished)throw new IOException("Duplicate barrier");barrierPublished=true;
        var evidence=new LinkedHashMap<String,Object>();evidence.put("nonce",nonce.toString());evidence.put("pid",ProcessHandle.current().pid());
        evidence.put("phase",phase.name());evidence.put("operation",operation);evidence.put("path",root.relativize(path).toString());
        evidence.put("journalWriteOrdinal",ordinal);evidence.put("journalWritesObserved",journalWrites);
        evidence.put("scope","Real P1 writer BEFORE operation, except explicit AFTER_COMMIT_RETURN. Not a P5 facade/catalog or power-loss proof.");
        Path pending=root.resolve("barrier.pending");Files.writeString(pending,JSON.toJson(evidence),StandardOpenOption.CREATE_NEW);
        try(var channel=FileChannel.open(pending,StandardOpenOption.WRITE)){channel.force(true);}
        Files.move(pending,root.resolve("barrier.json"));
        System.out.println("EXPERTPVP_P5_KILL_BARRIER "+JSON.toJson(evidence));System.out.flush();
        try{new CountDownLatch(1).await();}catch(InterruptedException interrupted){Thread.currentThread().interrupt();throw new IOException("Barrier interrupted instead of parent force-kill",interrupted);}
    }
}
