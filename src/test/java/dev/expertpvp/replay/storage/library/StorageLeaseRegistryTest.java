package dev.expertpvp.replay.storage.library;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

final class StorageLeaseRegistryTest {
    @TempDir Path temporary;
    private static final UUID RECORDING=new UUID(5,1),VIEW=new UUID(5,2);

    @Test void constructionAndDiagnosticsHaveNoFilesystemOrThreadSideEffects(){
        Path absent=temporary.resolve("not-created");var opened=new AtomicInteger();
        var registry=new StorageLeaseRegistry((path,options)->{opened.incrementAndGet();return FileChannel.open(path,options);},(path,channel)->channel.close());
        registry.diagnostics();assertEquals(0,opened.get());assertFalse(Files.exists(absent));
    }

    @Test void sharedReadersAcrossInstancesUseOneChannelAndLastCloseControlsWriteAdmission()throws Exception{
        var opened=new AtomicInteger();
        var first=new StorageLeaseRegistry((path,options)->{if(path.getFileName().toString().startsWith("record-"))opened.incrementAndGet();return FileChannel.open(path,options);},(path,channel)->channel.close());
        var second=new StorageLeaseRegistry();StorageLeaseRegistry.Token a,b;
        try(var gate=first.tryGate(temporary)){assertNotNull(gate);a=first.tryRecord(gate,RECORDING,StorageLeaseRegistry.Mode.READ);assertNotNull(a);}
        try(var gate=second.tryGate(temporary)){assertNotNull(gate);b=second.tryRecord(gate,RECORDING,StorageLeaseRegistry.Mode.READ);assertNotNull(b);assertNull(second.tryRecord(gate,RECORDING,StorageLeaseRegistry.Mode.WRITE));}
        assertEquals(1,opened.get(),"Same JVM shared readers must not open/lock the leaf twice");
        a.close();a.close();assertTrue(a.confirmedClosed());
        try(var gate=first.tryGate(temporary)){assertNull(first.tryRecord(gate,RECORDING,StorageLeaseRegistry.Mode.WRITE));}
        b.close();
        try(var gate=first.tryGate(temporary);var writer=first.tryRecord(gate,RECORDING,StorageLeaseRegistry.Mode.WRITE)){assertNotNull(writer);}
        assertTrue(Files.isRegularFile(temporary.resolve("catalog.lock")));assertTrue(Files.isRegularFile(temporary.resolve("record-"+RECORDING+".lock")),"Closing never unlinks lock leaves");
    }

    @Test void exclusiveWriterAndReviewLocksHaveSeparateIdentityAndProbeMustRemainHeld()throws Exception{
        var registry=new StorageLeaseRegistry();StorageLeaseRegistry.Token writer,review;
        try(var gate=registry.tryGate(temporary)){
            writer=registry.tryRecord(gate,RECORDING,StorageLeaseRegistry.Mode.WRITE);review=registry.tryReview(gate,VIEW);
            assertNotNull(writer);assertNotNull(review);assertNull(registry.tryRecord(gate,RECORDING,StorageLeaseRegistry.Mode.READ));assertNull(registry.probeExclusiveReview(gate,VIEW));
        }
        review.close();
        try(var gate=registry.tryGate(temporary);var cleanup=registry.probeExclusiveReview(gate,VIEW)){
            assertNotNull(cleanup);assertTrue(cleanup.review());assertEquals(StorageLeaseRegistry.Mode.WRITE,cleanup.mode());assertNull(registry.tryReview(gate,VIEW));
        }
        writer.close();assertTrue(Files.exists(temporary.resolve("review-"+VIEW+".lock")));
    }

    @Test void cap512DataTokensDoesNotConsumeCatalogControlAdmission()throws Exception{
        var registry=new StorageLeaseRegistry();var tokens=new ArrayList<StorageLeaseRegistry.Token>();
        try{
            try(var gate=registry.tryGate(temporary)){for(int n=0;n<StorageLeaseRegistry.MAX_TOKENS;n++){var token=registry.tryRecord(gate,RECORDING,StorageLeaseRegistry.Mode.READ);assertNotNull(token);tokens.add(token);}assertNull(registry.tryReview(gate,VIEW));}
            try(var control=registry.tryGate(temporary)){assertNotNull(control,"Catalog control remains available when all data tokens are issued");}
        }finally{for(var token:tokens)token.close();}
        try(var gate=registry.tryGate(temporary);var review=registry.tryReview(gate,VIEW)){assertNotNull(review);}
    }

    @Test void gateCloseFailureRetainsJvmAndOsProtectionUntilRealRetry()throws Exception{
        var fail=new AtomicBoolean(true);var registry=new StorageLeaseRegistry((path,options)->FileChannel.open(path,options),(path,channel)->{
            if(path.getFileName().toString().equals("catalog.lock")&&fail.compareAndSet(true,false))throw new IOException("Before actual gate close");channel.close();
        });
        var gate=registry.tryGate(temporary);assertNotNull(gate);
        var failure=assertThrows(StorageLeaseRegistry.LeaseException.class,gate::close);assertEquals(StorageModel.Code.CLOSE_UNCERTAIN,failure.code());
        assertFalse(gate.confirmedClosed());assertTrue(gate.closeUncertain());assertNull(new StorageLeaseRegistry().tryGate(temporary));
        gate.close();assertTrue(gate.confirmedClosed());assertFalse(gate.closeUncertain());
        try(var next=new StorageLeaseRegistry().tryGate(temporary)){assertNotNull(next);}
    }

    @Test void tokenCloseFailureKeepsReferenceAndExclusiveProbeBusyUntilConfirmedRetry()throws Exception{
        var fail=new AtomicBoolean(true);var registry=new StorageLeaseRegistry((path,options)->FileChannel.open(path,options),(path,channel)->{
            if(path.getFileName().toString().startsWith("record-")&&fail.compareAndSet(true,false))throw new IOException("Before actual record close");channel.close();
        });
        StorageLeaseRegistry.Token token;try(var gate=registry.tryGate(temporary)){token=registry.tryRecord(gate,RECORDING,StorageLeaseRegistry.Mode.READ);}
        assertThrows(StorageLeaseRegistry.LeaseException.class,token::close);assertTrue(token.closeUncertain());assertFalse(token.confirmedClosed());
        try(var gate=registry.tryGate(temporary)){assertNull(registry.tryRecord(gate,RECORDING,StorageLeaseRegistry.Mode.WRITE));assertNull(registry.tryRecord(gate,RECORDING,StorageLeaseRegistry.Mode.READ));}
        token.close();assertTrue(token.confirmedClosed());
        try(var gate=registry.tryGate(temporary);var writer=registry.tryRecord(gate,RECORDING,StorageLeaseRegistry.Mode.WRITE)){assertNotNull(writer);}
    }

    @Test @Timeout(30) void actualOtherJvmCanShareReadersButCannotTakeWriterOrCatalogGate()throws Exception{
        var registry=new StorageLeaseRegistry();
        try(var gate=registry.tryGate(temporary)){assertEquals("BUSY",probe("GATE",RECORDING));}
        StorageLeaseRegistry.Token reader;try(var gate=registry.tryGate(temporary)){reader=registry.tryRecord(gate,RECORDING,StorageLeaseRegistry.Mode.READ);}
        try{assertEquals("ACQUIRED",probe("READ",RECORDING));assertEquals("BUSY",probe("WRITE",RECORDING));}
        finally{reader.close();}
        assertEquals("ACQUIRED",probe("WRITE",RECORDING));
        StorageLeaseRegistry.Token review;try(var gate=registry.tryGate(temporary)){review=registry.tryReview(gate,VIEW);}
        try{assertEquals("BUSY",probe("EXCLUSIVE_REVIEW",VIEW));}finally{review.close();}
        assertEquals("ACQUIRED",probe("EXCLUSIVE_REVIEW",VIEW));
    }

    @Test @Timeout(15) void exceptionAfterActualCloseCannotBeLaunderedThroughNoOpRetry()throws Exception{
        assertEquals("PASS_UNCERTAIN_PROTECTION_RETAINED",probe("UNCERTAIN_AFTER_CLOSE",RECORDING));
    }

    @Test void busyAdmissionCloseFailureReturnsAnExplicitRetainedOwner()throws Exception{
        var fail=new AtomicBoolean(true);var registry=new StorageLeaseRegistry((path,options)->FileChannel.open(path,options),(path,channel)->{
            if(path.getFileName().toString().startsWith("record-")&&fail.compareAndSet(true,false))throw new IOException("Busy admission cleanup close failed");channel.close();
        });
        try(var external=FileChannel.open(temporary.resolve("record-"+RECORDING+".lock"),StandardOpenOption.CREATE,StandardOpenOption.READ,StandardOpenOption.WRITE);var held=external.lock();var gate=registry.tryGate(temporary)){
            var failure=assertThrows(StorageLeaseRegistry.LeaseException.class,()->registry.tryRecord(gate,RECORDING,StorageLeaseRegistry.Mode.READ));assertEquals(StorageModel.Code.CLOSE_UNCERTAIN,failure.code());
            var retained=failure.retainedToken();assertNotNull(retained);assertFalse(retained.confirmedClosed());retained.close();assertTrue(retained.confirmedClosed());
        }
    }

    private String probe(String operation,UUID id)throws Exception{
        var entries=new LinkedHashSet<String>();for(Class<?> type:new Class<?>[]{StorageLeaseRegistryProbe.class,StorageLeaseRegistry.class})entries.add(Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toString());
        String executable=System.getProperty("os.name").startsWith("Windows")?"java.exe":"java";Path log=temporary.resolve("probe-"+UUID.randomUUID()+".log");
        Process child=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin",executable).toString(),"-Xmx64m","-cp",String.join(java.io.File.pathSeparator,entries),StorageLeaseRegistryProbe.class.getName(),temporary.toString(),operation,id.toString()).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try{assertTrue(child.waitFor(8,TimeUnit.SECONDS),"Owned lock child timed out");assertEquals(0,child.exitValue(),()->read(log));return Files.readString(log).strip();}
        finally{if(child.isAlive()){child.destroyForcibly();child.waitFor(3,TimeUnit.SECONDS);}}
    }
    private static String read(Path path){try{return Files.readString(path);}catch(Exception ignored){return "No child output";}}
}
