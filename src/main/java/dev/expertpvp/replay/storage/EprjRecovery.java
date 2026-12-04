package dev.expertpvp.replay.storage;

import dev.expertpvp.replay.model.EprjModel.*;
import java.io.IOException;
import java.nio.*;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.UUID;

/** Valid-prefix recovery creates a separate managed copy; the original .part is never modified. */
public final class EprjRecovery {
    private EprjRecovery(){}
    public enum Status {RECOVERED_PARTIAL}
    public record RecoveryResult(Status status,Path recoveredJournal,Path manifest,long recoveredBytes,
                                 int recoveredFrames,long recoveredEvents,CheckpointIndex checkpoint,String stopReason){ }
    public static RecoveryResult recover(Path sourcePart,Path managedDestination,EprjLimits limits)throws IOException{return recover(sourcePart,managedDestination,limits,new ByteBudget(limits.managedBytes()));}
    public static RecoveryResult recover(Path sourcePart,Path managedDestination,EprjLimits limits,ByteBudget sharedBudget)throws IOException{
        Path source=sourcePart.toAbsolutePath().normalize();BasicFileAttributes before=Files.readAttributes(source,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
        if(!before.isRegularFile()||before.isSymbolicLink()||before.isOther())throw new EprjException("PATH","Recovery source must be a regular non-symbolic file");
        EprjPaths.directory(source.getParent());Path destination=EprjPaths.directory(managedDestination);
        var prefix=EprjJournalReader.scanPrefix(source,limits,sharedBudget);
        if(prefix.validEndOffset()<64)throw new EprjException("RECOVERY","No valid EPRJ header prefix");
        UUID recoveredId=UUID.randomUUID();Path target=EprjPaths.newFile(destination.resolve(recoveredId+".eprj"),".eprj");Path staging=target.resolveSibling(target.getFileName()+".part");Path manifest=target.resolveSibling(recoveredId+".json");EprjPaths.absent(staging);EprjPaths.absent(manifest);
        long end=prefix.validEndOffset();int count=prefix.frameCount();
        try(var reservation=sharedBudget.reserve(65536+64);FileChannel input=FileChannel.open(source,StandardOpenOption.READ)){
            if(prefix.complete()){end=footerOffset(input,end,limits.maxFrames());count--;}
            ByteBuffer headerBytes=ByteBuffer.allocate(64);readAt(input,headerBytes,0);Header original=EprjWire.decodeHeader(headerBytes.array());Header recovered=new Header(recoveredId,original.createdMillis(),original.protocolId(),original.requiredFlags());
            try(FileChannel output=FileChannel.open(staging,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE)){
                write(output,ByteBuffer.wrap(EprjWire.encodeHeader(recovered)));ByteBuffer buffer=ByteBuffer.allocate(65536);long position=64;
                while(position<end){buffer.clear();buffer.limit((int)Math.min(buffer.capacity(),end-position));readAt(input,buffer,position);buffer.flip();write(output,buffer);position+=buffer.limit();}
                output.force(true);
            }
            BasicFileAttributes after=Files.readAttributes(source,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
            if(before.size()!=after.size()||!before.lastModifiedTime().equals(after.lastModifiedTime())||!java.util.Objects.equals(before.fileKey(),after.fileKey()))throw new EprjException("SOURCE_CHANGED","Source changed during recovery; staging retained for inspection");
        }
        // Revalidate copied bytes before publication. A complete footer was deliberately removed.
        var copied=EprjJournalReader.scanPrefix(staging,limits,sharedBudget);
        if(copied.validEndOffset()!=end||copied.complete())throw new EprjException("RECOVERY","Copied prefix failed bounded revalidation");
        EprjPaths.absent(target);Files.move(staging,target);
        String reason=prefix.complete()?"Unpublished complete journal recovered as a separate partial candidate":prefix.reason();
        String json="{\n  \"schemaVersion\":1,\n  \"recordingId\":\""+recoveredId+"\",\n  \"status\":\"RECOVERED_PARTIAL\",\n  \"journal\":\""+target.getFileName()+"\",\n  \"recoveredBytes\":"+end+",\n  \"originalPreserved\":true,\n  \"directoryFsyncGuaranteed\":false\n}\n";
        Path metaStaging=manifest.resolveSibling(manifest.getFileName()+".staging-"+UUID.randomUUID());
        try(FileChannel file=FileChannel.open(metaStaging,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE)){write(file,ByteBuffer.wrap(json.getBytes(StandardCharsets.UTF_8)));file.force(true);}
        EprjPaths.absent(manifest);Files.move(metaStaging,manifest);
        return new RecoveryResult(Status.RECOVERED_PARTIAL,target,manifest,end,count,prefix.eventCount(),prefix.lastGoodCheckpoint(),reason);
    }
    private static long footerOffset(FileChannel input,long end,int maxFrames)throws IOException{
        long offset=64;int count=0;ByteBuffer bytes=ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN);
        while(offset<end){if(++count>maxFrames)throw new EprjException("FRAME_COUNT","Recovery frame cap");bytes.clear();readAt(input,bytes,offset);bytes.flip();int stored=bytes.getInt();bytes.getInt();int type=bytes.getShort()&65535;if(type==51)return offset;if(stored<0||stored>1_048_576||32L+stored>end-offset)throw new EprjException("RECOVERY","Invalid previously verified frame extent");offset+=32L+stored;}
        throw new EprjException("RECOVERY","Complete prefix has no footer");
    }
    private static void readAt(FileChannel channel,ByteBuffer data,long position)throws IOException{int stalls=0;while(data.hasRemaining()){int n=channel.read(data,position);if(n<0)throw new EprjException("TRUNCATED","Source prefix shortened");if(n==0){if(++stalls>16)throw new IOException("Read made no progress");}else{position+=n;stalls=0;}}}
    private static void write(FileChannel channel,ByteBuffer data)throws IOException{int stalls=0;while(data.hasRemaining()){int n=channel.write(data);if(n==0){if(++stalls>16)throw new IOException("Write made no progress");}else stalls=0;}}
}
