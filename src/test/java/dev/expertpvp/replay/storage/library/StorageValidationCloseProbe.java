package dev.expertpvp.replay.storage.library;

import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.storage.*;
import dev.expertpvp.replay.storage.fs.*;
import java.io.IOException;
import java.nio.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

/** Intentional permanently uncertain OS owner is isolated in this QA child, never the JUnit parent. */
public final class StorageValidationCloseProbe {
    public static void main(String[] args)throws Exception{
        Path root=Path.of(args[0]);UUID id=UUID.randomUUID(),match=UUID.randomUUID();var actual=new AtomicReference<FileChannel>();
        var service=new ReplayStorageService(root,new ByteBudget(EprjLimits.DEFAULT.managedBytes()),Clock.systemUTC(),new ManagedFileAccess(root),new StorageLeaseRegistry(),path->{var opened=FileChannel.open(path,StandardOpenOption.READ);actual.set(opened);return new FailingClose(opened);});
        var permit=service.beginWrite(id,match,1024*1024).get(8,TimeUnit.SECONDS);
        String meta="{\"gameVersion\":\"1.21.11\",\"modVersion\":\"0.3.0-alpha.1\",\"formatFeatures\":[\"payload-schema-1\"],\"dictionaryVersion\":1,\"capturePolicy\":\"CLIENT_OBSERVED_BOUNDED\",\"privacyFlags\":{\"recordChat\":false,\"recordTokens\":false,\"recordHiddenInventories\":false,\"uploadTelemetry\":false}}";
        try(var writer=new EprjJournalWriter(permit.path(),new Header(id,0,774,1),EprjLimits.DEFAULT,EprjJournalWriter.FaultInjector.NONE,new ByteBudget(EprjLimits.DEFAULT.managedBytes()),permit.createJournalIo())){
            writer.append(new Frame(0,0,FrameType.META,true,new Meta(meta)));writer.append(new Frame(1,1,FrameType.EPOCH_BEGIN,true,new EventBatch(FrameType.EPOCH_BEGIN,List.of(new TimedEvent(new Stamp(1,1,1),new EpochBegin(1,"minecraft:overworld",0,64,0,Reason.MANUAL,null))))));writer.commit(Reason.MANUAL);
        }
        try{service.publishWrite(permit,new ReplayStorageService.ClosedSegment(Reason.MANUAL)).get(8,TimeUnit.SECONDS);throw new AssertionError("Validation close fault was ignored");}catch(ExecutionException expected){}
        if(actual.get()==null||!actual.get().isOpen()||!permit.closeUncertain())throw new AssertionError("Physical failed-close channel or explicit ownership lost");
        permit.close();try{permit.closedFuture().get(8,TimeUnit.SECONDS);throw new AssertionError("Failed close falsely acknowledged");}catch(ExecutionException expected){}
        if(permit.confirmedClosed()||!permit.closeUncertain()||service.diagnostics().permits()==0||service.diagnostics().nativeHandles()==0)throw new AssertionError("Protected owners falsely released");
        var locks=new StorageLeaseRegistry();try(var gate=locks.tryGate(root.resolve("leases"))){if(gate==null||locks.tryRecord(gate,id,StorageLeaseRegistry.Mode.WRITE)!=null)throw new AssertionError("Writer exclusion disappeared after validation close failed");}
        if(!Files.isRegularFile(permit.path()))throw new AssertionError("Failed-close publication deleted its journal");
        System.out.println("PASS_ACTUAL_VALIDATION_CLOSE_UNCERTAIN_RETAINS_OS_OWNER");System.out.flush();
        // JVM exit, rather than a fake close receipt, finally retires this deliberately stranded QA OS handle.
    }
    private static final class FailingClose extends FileChannel {
        private final FileChannel actual;FailingClose(FileChannel actual){this.actual=actual;}
        protected void implCloseChannel()throws IOException{throw new IOException("Before actual validation FileChannel close");}
        public int read(ByteBuffer value)throws IOException{return actual.read(value);}
        public int read(ByteBuffer value,long at)throws IOException{return actual.read(value,at);}
        public long read(ByteBuffer[] values,int offset,int length)throws IOException{return actual.read(values,offset,length);}
        public int write(ByteBuffer value)throws IOException{return actual.write(value);}
        public int write(ByteBuffer value,long at)throws IOException{return actual.write(value,at);}
        public long write(ByteBuffer[] values,int offset,int length)throws IOException{return actual.write(values,offset,length);}
        public long position()throws IOException{return actual.position();}
        public FileChannel position(long at)throws IOException{actual.position(at);return this;}
        public long size()throws IOException{return actual.size();}
        public FileChannel truncate(long size)throws IOException{actual.truncate(size);return this;}
        public void force(boolean metadata)throws IOException{actual.force(metadata);}
        public long transferTo(long at,long count,WritableByteChannel target)throws IOException{return actual.transferTo(at,count,target);}
        public long transferFrom(ReadableByteChannel source,long at,long count)throws IOException{return actual.transferFrom(source,at,count);}
        public MappedByteBuffer map(MapMode mode,long at,long size)throws IOException{return actual.map(mode,at,size);}
        public FileLock lock(long at,long size,boolean shared)throws IOException{return actual.lock(at,size,shared);}
        public FileLock tryLock(long at,long size,boolean shared)throws IOException{return actual.tryLock(at,size,shared);}
    }
}
