package dev.expertpvp.replay.storage.fs;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedChannelException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import dev.expertpvp.replay.storage.fs.ManagedFileAccess.GuardedDirectory;
import static org.junit.jupiter.api.Assertions.*;
import static dev.expertpvp.replay.storage.fs.ManagedFileAccess.*;

/** Real native fixtures use only fresh owned temp trees, retained for inspection. */
class ManagedFileAccessTest {
    private static Path fixture()throws IOException {
        org.junit.jupiter.api.Assumptions.assumeTrue(supported(),"Windows x64 native strategy only");
        return Files.createTempDirectory("expertpvp-p5-fs-test-");
    }
    private static FileIdentity write(GuardedDirectory directory,String leaf,byte[] bytes)throws IOException {
        try(var file=directory.createNew(leaf)){var buffer=ByteBuffer.wrap(bytes);while(buffer.hasRemaining())file.channel().write(buffer);file.force();return file.identity(bytes.length,()->false);}
    }
    private static ManagedFsException code(Code expected,org.junit.jupiter.api.function.Executable action){var failure=assertThrows(ManagedFsException.class,action);assertEquals(expected,failure.code());return failure;}

    @Test void constructionHasNoIoAndNamesAreClosed(){
        Path missing=Path.of(System.getProperty("java.io.tmpdir"),"expertpvp-never-created-"+UUID.randomUUID());
        var access=new ManagedFileAccess(missing);assertFalse(Files.exists(missing));assertEquals(0,access.diagnostics().liveHandles());assertFalse(access.diagnostics().scratchAllocated());
        for(String invalid:List.of("",".","..","../x","a/b","a\\b","a:b","CON","con.txt","LPT9.bin","leaf.","leaf ","x\u0000y","x?"))assertThrows(IllegalArgumentException.class,()->validateLeaf(invalid),invalid);
        assertEquals("00000000000000000001.json",validateLeaf("00000000000000000001.json"));
    }
    @Test void nativeHashChannelSlicesAndScratchReturnToIdle()throws Exception {
        Path root=fixture();var access=new ManagedFileAccess(root);
        try(var directory=access.pin(root.resolve("a/b"),true)){
            byte[] bytes=new byte[170003];for(int i=0;i<bytes.length;i++)bytes[i]=(byte)(i*31);
            FileIdentity expected=write(directory,"data",bytes);assertEquals("5ded86968b185ce9be396e1c7db08bf2214d146fb8f483814c22c8099b0d3c13",expected.sha256());
            try(var file=directory.openRead("data")){
                file.channel().position(17);assertTrue(file.identity(bytes.length,()->false).matches(expected));assertEquals(17,file.channel().position());
                var output=ByteBuffer.allocateDirect(4096);int count=file.channel().read(output);assertEquals(4096,count);output.flip();for(int i=0;i<count;i++)assertEquals(bytes[17+i],output.get());
                byte[] padded=new byte[128];var slice=ByteBuffer.wrap(padded,7,80).slice();file.channel().position(3);assertEquals(80,file.channel().read(slice));for(int i=0;i<80;i++)assertEquals(bytes[i+3],padded[i+7]);
                code(Code.SIZE_LIMIT,()->file.identity(10,()->false));code(Code.CANCELLED,()->file.identity(bytes.length,()->true));
                assertFalse(access.diagnostics().scratchAllocated());
            }
        }assertEquals(0,access.diagnostics().liveHandles());
    }
    @Test void heldNativeReadBlocksWritesRenameAndDeletion()throws Exception {
        Path root=fixture();var access=new ManagedFileAccess(root);
        try(var directory=access.pin(root.resolve("managed"),true)){
            var identity=write(directory,"data",new byte[]{1,2,3});
            try(var file=directory.openRead("data")){
                assertThrows(IOException.class,()->Files.writeString(directory.path().resolve("data"),"outside write"));
                assertThrows(IOException.class,()->Files.move(directory.path(),root.resolve("renamed")));
                code(Code.BUSY,()->directory.delete("data",identity,3,()->false));
                assertTrue(file.identity(3,()->false).matches(identity));
                assertTrue(access.retryPendingCloses().confirmed());assertTrue(file.channel().isOpen());
            }
        }assertEquals(0,access.diagnostics().liveHandles());
    }
    @Test void nativeMoveNeverReplacesAndUsesSameSourceIdentity()throws Exception {
        Path root=fixture();var access=new ManagedFileAccess(root);
        try(var source=access.pin(root.resolve("temp"),true);var target=access.pin(root.resolve("saved"),true)){
            var original=write(source,"item",new byte[]{1,2});var existing=write(target,"item",new byte[]{8,9});
            code(Code.UNSUPPORTED,()->source.move("item",target,"item",original,existing));
            assertThrows(ManagedFsException.class,()->source.move("item",target,"item",original,null));
            assertTrue(source.identity("item",2,()->false).matches(original));assertTrue(target.identity("item",2,()->false).matches(existing));
            var moved=source.move("item",target,"new",original,null);assertTrue(moved.confirmed());assertTrue(original.sameObject(moved.identity()));assertEquals(original.sha256(),moved.identity().sha256());assertTrue(source.absent("item"));
        }assertEquals(0,access.diagnostics().liveHandles());
    }
    @Test void changedHashOrCancelledDeletePreservesSource()throws Exception {
        Path root=fixture();var access=new ManagedFileAccess(root);
        try(var directory=access.pin(root,true)){
            var actual=write(directory,"item",new byte[]{4,5});var wrong=new FileIdentity(actual.volumeSerial(),actual.fileId(),actual.finalPath(),actual.size(),"0".repeat(64),1);
            code(Code.IDENTITY_MISMATCH,()->directory.delete("item",wrong,2,()->false));code(Code.CANCELLED,()->directory.delete("item",actual,2,()->true));
            assertTrue(directory.identity("item",2,()->false).matches(actual));
        }assertEquals(0,access.diagnostics().liveHandles());
    }
    @Test void emptyDirectoryDeleteRequiresExactOwnedIdentity()throws Exception {
        Path root=fixture();var access=new ManagedFileAccess(root);ManagedFileAccess.DirectoryIdentity owned,other;
        try(var directory=access.pin(root.resolve("staging").resolve("owned"),true)){owned=directory.identity();}
        try(var directory=access.pin(root.resolve("staging").resolve("other"),true)){other=directory.identity();}
        try(var staging=access.pin(root.resolve("staging"),false)){
            code(Code.IDENTITY_MISMATCH,()->staging.deleteEmptyDirectory("owned",other,()->false));assertTrue(Files.isDirectory(staging.path().resolve("owned")));
            var deleted=staging.deleteEmptyDirectory("owned",owned,()->false);assertTrue(deleted.deleted());assertTrue(staging.absent("owned"));
        }assertEquals(0,access.diagnostics().liveHandles());
    }
    @Test void nativeJunctionAndHardlinkNeverReachOutsideSentinel()throws Exception {
        Path root=fixture();Path outside=Files.createDirectory(root.resolve("outside"));Path sentinel=outside.resolve("sentinel");Files.writeString(sentinel,"outside sentinel");Path managed=Files.createDirectory(root.resolve("managed"));
        Path junction=managed.resolve("junction");var process=new ProcessBuilder("cmd.exe","/d","/c","mklink","/J",junction.toString(),outside.toString()).redirectErrorStream(true).start();String result=new String(process.getInputStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);assertTrue(process.waitFor(10,TimeUnit.SECONDS));assertEquals(0,process.exitValue(),result);
        var access=new ManagedFileAccess(managed);code(Code.REPARSE_POINT,()->access.pin(junction,false));assertEquals(0,access.diagnostics().liveHandles());
        try(var directory=access.pin(managed,false)){
            Files.createLink(managed.resolve("hardlink"),sentinel);code(Code.HARD_LINK,()->directory.openRead("hardlink"));
        }
        assertEquals("outside sentinel",Files.readString(sentinel));assertEquals(0,access.diagnostics().liveHandles());
    }
    @Test void actualConcurrentLeafSwapAndParentRenameAreDeniedAtDeleteBoundary()throws Exception {
        Path root=fixture();Path managed=root.resolve("managed");AtomicInteger denied=new AtomicInteger();AtomicReference<Throwable> failure=new AtomicReference<>();
        var access=new ManagedFileAccess(managed,(operation,path)->{
            if(operation!=Operation.BEFORE_DELETE)return;
            var thread=new Thread(()->{try{try{Files.move(path,root.resolve("stolen"));}catch(IOException expected){denied.incrementAndGet();}try{Files.move(managed,root.resolve("renamed"));}catch(IOException expected){denied.incrementAndGet();}}catch(Throwable error){failure.set(error);}},"owned-p5-race-fixture");
            thread.start();try{thread.join(5000);}catch(InterruptedException error){Thread.currentThread().interrupt();throw new IOException(error);}if(thread.isAlive())throw new IOException("Own race fixture timed out");
        });
        try(var directory=access.pin(managed,true)){
            var identity=write(directory,"item",new byte[]{6});var deleted=directory.delete("item",identity,1,()->false);assertTrue(deleted.deleted());assertEquals(2,denied.get());assertNull(failure.get());assertFalse(Files.exists(root.resolve("stolen")));assertFalse(Files.exists(root.resolve("renamed")));
        }assertEquals(0,access.diagnostics().liveHandles());
    }
    @Test void linkCountIsRecheckedImmediatelyBeforeDisposition()throws Exception {
        Path root=fixture();AtomicBoolean armed=new AtomicBoolean();var access=new ManagedFileAccess(root,(operation,path)->{if(operation==Operation.BEFORE_DELETE&&armed.get())Files.createLink(root.resolve("added-link"),path);});
        try(var directory=access.pin(root,false)){
            var identity=write(directory,"item",new byte[]{1});armed.set(true);code(Code.HARD_LINK,()->directory.delete("item",identity,1,()->false));assertArrayEquals(new byte[]{1},Files.readAllBytes(root.resolve("item")));assertArrayEquals(new byte[]{1},Files.readAllBytes(root.resolve("added-link")));
        }assertEquals(0,access.diagnostics().liveHandles());
    }
    @Test void closeFaultRemainsChargedAndPendingRetryNeverClosesActivePermits()throws Exception {
        Path root=fixture();AtomicBoolean armed=new AtomicBoolean();AtomicInteger failures=new AtomicInteger(1);var access=new ManagedFileAccess(root,(operation,path)->{if(operation==Operation.BEFORE_CLOSE&&path.endsWith("doomed")&&armed.get()&&failures.getAndDecrement()>0)throw new IOException("injected close");});
        var directory=access.pin(root,false);var identity=write(directory,"doomed",new byte[]{1});write(directory,"active",new byte[]{2});var active=directory.openRead("active");armed.set(true);
        var deleted=directory.delete("doomed",identity,1,()->false);assertEquals(Code.CLOSE_UNCERTAIN,deleted.code());assertTrue(deleted.dispositionRequested());assertFalse(deleted.deleted());assertEquals(1,access.diagnostics().uncertainHandles());
        assertTrue(access.retryPendingCloses().confirmed());assertTrue(directory.absent("doomed"));assertTrue(active.channel().isOpen());assertEquals(1,active.identity(1,()->false).size());
        assertEquals(Code.BUSY,directory.closeReceipt().code());assertTrue(active.closeReceipt().confirmed());assertTrue(access.retryPendingCloses().confirmed());assertEquals(0,access.diagnostics().liveHandles());
    }
    @Test void postDispositionFailureIsNotReportedAsSuccessfulDeletion()throws Exception {
        Path root=fixture();var access=new ManagedFileAccess(root,(operation,path)->{if(operation==Operation.AFTER_DELETE_REQUEST)throw new IOException("injected post-disposition failure");});
        try(var directory=access.pin(root,false)){
            var identity=write(directory,"item",new byte[]{1});var receipt=directory.delete("item",identity,1,()->false);assertEquals(Code.IO_FAILED,receipt.code());assertTrue(receipt.dispositionRequested());assertTrue(receipt.absenceConfirmed());assertFalse(receipt.deleted());assertTrue(directory.absent("item"));
        }assertEquals(0,access.diagnostics().liveHandles());
    }
    @Test void failedOpenCleanupRetainsOrphanNativeHandleUntilRetry()throws Exception {
        Path root=fixture();AtomicBoolean armed=new AtomicBoolean();AtomicBoolean failClose=new AtomicBoolean(true);var access=new ManagedFileAccess(root,(operation,path)->{if(path.endsWith("item")&&armed.get()){if(operation==Operation.AFTER_OPEN)throw new IOException("injected admission failure");if(operation==Operation.BEFORE_CLOSE&&failClose.getAndSet(false))throw new IOException("injected failed cleanup close");}});
        try(var directory=access.pin(root,false)){
            write(directory,"item",new byte[]{1});int initial=access.diagnostics().liveHandles();armed.set(true);assertThrows(IOException.class,()->directory.openRead("item"));assertEquals(initial+1,access.diagnostics().liveHandles());assertEquals(1,access.diagnostics().uncertainHandles());assertTrue(access.retryPendingCloses().confirmed());assertEquals(initial,access.diagnostics().liveHandles());
        }assertEquals(0,access.diagnostics().liveHandles());
    }
    @Test void closeRequestedFileCannotBeUsedAfterNativeCloseFault()throws Exception {
        Path root=fixture();AtomicBoolean fail=new AtomicBoolean(true);var access=new ManagedFileAccess(root,(operation,path)->{if(operation==Operation.BEFORE_CLOSE&&path.endsWith("item")&&fail.getAndSet(false))throw new IOException("close fault");});
        try(var directory=access.pin(root,false)){
            var file=directory.createNew("item");assertFalse(file.closeReceipt().confirmed());assertThrows(ClosedChannelException.class,()->file.channel().read(ByteBuffer.allocate(1)));assertTrue(access.retryPendingCloses().confirmed());assertFalse(file.channel().isOpen());
        }assertEquals(0,access.diagnostics().liveHandles());
    }
    @Test void exactEmptyDirectoryCanBeRetiredOnlyThroughDestructivePin()throws Exception {
        Path root=fixture(),target=root.resolve("catalog").resolve(UUID.randomUUID().toString());var access=new ManagedFileAccess(root);
        try(var ordinary=access.pin(target,true)){code(Code.UNSUPPORTED,ordinary::deleteEmpty);}
        try(var retiring=access.pinForRetirement(target)){var receipt=retiring.deleteEmpty();assertTrue(receipt.deleted());assertTrue(receipt.close().confirmed());}
        assertFalse(Files.exists(target));assertEquals(0,access.diagnostics().liveHandles());
    }
    @Test void externalGuardIsReadOnlyAndUnsupportedPathsFailClosed()throws Exception {
        Path root=fixture();Files.writeString(root.resolve("source"),"source");var access=ManagedFileAccess.readOnly(root);
        code(Code.UNSUPPORTED,()->access.pin(root,true));try(var directory=access.pin(root,false)){
            var identity=directory.identity("source",6,()->false);code(Code.UNSUPPORTED,()->directory.createNew("new"));code(Code.UNSUPPORTED,()->directory.delete("source",identity,6,()->false));assertEquals("source",Files.readString(root.resolve("source")));
        }
        var unsupported=new ManagedFileAccess(Path.of("\\\\server\\share\\owned"));code(Code.UNSAFE_PATH,()->unsupported.pin(unsupported.root(),false));assertEquals(0,unsupported.diagnostics().liveHandles());
    }
}
