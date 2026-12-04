package dev.expertpvp.replay.storage.fs;

import java.nio.ByteBuffer;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Standalone controlled native fixture; no Minecraft, Gradle, UI or cleanup outside its new temp tree. */
public final class ManagedFileAccessNativeProbe {
    private static void require(boolean condition,String text){if(!condition)throw new AssertionError(text);}
    public static void main(String[] args)throws Exception{
        Path parent=Path.of(System.getenv("LOCALAPPDATA"),"ExpertPvP-QA");
        if(!Files.isDirectory(parent))throw new IllegalStateException("Dedicated QA parent must already exist");
        Path fixture=Files.createTempDirectory(parent,"p5-fs-native-");Path outside=Files.createDirectory(fixture.resolve("outside"));Path sentinel=outside.resolve("sentinel.txt");Files.writeString(sentinel,"OWN OUTSIDE SENTINEL DO NOT DELETE");
        var rows=new ArrayList<String>();var fs=new ManagedFileAccess(fixture.resolve("managed"));
        try(var temp=fs.pin(fixture.resolve("managed/temp"),true);var saved=fs.pin(fixture.resolve("managed/saved"),true)){
            byte[] data=new byte[170003];for(int i=0;i<data.length;i++)data[i]=(byte)(i*31);
            FileIdentity identity;
            try(var file=temp.createNew("recording.bin")){ByteBuffer source=ByteBuffer.wrap(data);while(source.hasRemaining())file.channel().write(source);file.force();file.channel().position(17);identity=file.identity(data.length,()->false);require(file.channel().position()==17,"Hash changed logical channel cursor");require(identity.size()==data.length,"Wrong native size");}
            rows.add("CREATE_HASH_FORCE_OK:"+identity.sha256());
            try(var held=temp.openRead("recording.bin")){
                boolean writeBlocked=false;try{Files.writeString(temp.path().resolve("recording.bin"),"BAD");}catch(java.io.IOException expected){writeBlocked=true;}require(writeBlocked,"Live native source allowed path write");
                boolean renameBlocked=false;try{Files.move(temp.path(),temp.path().resolveSibling("renamed"));}catch(java.io.IOException expected){renameBlocked=true;}require(renameBlocked,"Pinned ancestry allowed rename");
                require(held.identity(data.length,()->false).matches(identity),"Held source bytes changed");
            }
            rows.add("HELD_READ_WRITE_AND_PARENT_RENAME_BLOCKED");
            var moved=temp.move("recording.bin",saved,"recording.bin",identity,null);require(moved.confirmed(),"Move receipt "+moved);require(temp.absent("recording.bin"),"Old source still exists");require(saved.identity("recording.bin",data.length,()->false).matches(moved.identity()),"Moved file not verified");rows.add("NONREPLACING_HANDLE_MOVE_OK");
            var deleted=saved.delete("recording.bin",moved.identity(),data.length,()->false);require(deleted.deleted(),"Delete receipt "+deleted);require(saved.absent("recording.bin"),"Deletion not confirmed");rows.add("SAME_HANDLE_DELETE_CONFIRMED");
            Files.createLink(temp.path().resolve("hardlink.bin"),sentinel);boolean hardLink=false;try(var rejected=temp.openRead("hardlink.bin")){throw new AssertionError("Hardlink opened");}catch(ManagedFsException expected){hardLink=expected.code()==ManagedFileAccess.Code.HARD_LINK;}require(hardLink,"Hardlink was not rejected");rows.add("HARD_LINK_REJECTED_SENTINEL_PRESERVED");
        }
        require(fs.diagnostics().liveHandles()==0,"Native handles leaked: "+fs.diagnostics());
        var closeOnce=new AtomicBoolean(true);var failing=new ManagedFileAccess(fixture.resolve("fault"),(operation,path)->{if(operation==ManagedFileAccess.Operation.BEFORE_CLOSE&&path.getFileName()!=null&&path.getFileName().toString().equals("leaf.bin")&&closeOnce.getAndSet(false))throw new java.io.IOException("Own injected close before native close");});
        try(var dir=failing.pin(fixture.resolve("fault"),true)){
            var leaf=dir.createNew("leaf.bin");leaf.channel().write(ByteBuffer.wrap(new byte[]{1,2,3}));require(!leaf.closeReceipt().confirmed(),"Close fault falsely confirmed");require(failing.diagnostics().uncertainHandles()==1,"Close fault lost handle charge");require(leaf.closeReceipt().confirmed(),"Close retry failed");
        }
        require(failing.diagnostics().liveHandles()==0,"Close fault left native handles");rows.add("CLOSE_UNCERTAIN_RETRY_OK");
        require(Files.readString(sentinel).equals("OWN OUTSIDE SENTINEL DO NOT DELETE"),"Outside sentinel changed");
        System.out.println("FIXTURE="+fixture);for(String row:rows)System.out.println(row);System.out.println("NATIVE_PROBE_PASS no outside/user deletion; fixtures retained");
    }
}
