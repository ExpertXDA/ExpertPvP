package dev.expertpvp.music;

import dev.expertpvp.music.bridge.MusicBridgeSupervisor;
import dev.expertpvp.replay.storage.fs.FileIdentity;
import dev.expertpvp.replay.storage.fs.ManagedFileAccess;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Creates and authenticates a fresh Windows helper while native handles pin its path and bytes. */
final class WindowsMusicHelper implements MusicBridgeSupervisor.ProcessLauncher {
    private static final int MAX_BYTES=2*1024*1024;
    private static final String RESOURCE="/assets/expertpvp/native/windows-x86_64/ExpertMusicGsmtc.exe";
    private final Path directory;
    private final byte[] expectedBytes;
    private final String expectedHash;

    static WindowsMusicHelper bundled(Path directory)throws IOException {
        byte[] bytes;
        try(var input=MusicService.class.getResourceAsStream(RESOURCE)){
            if(input==null)throw new IOException("MISSING_HELPER");
            bytes=input.readNBytes(MAX_BYTES+1);
        }
        if(bytes.length>MAX_BYTES)throw new IOException("HELPER_SIZE");
        return new WindowsMusicHelper(directory,bytes);
    }

    private WindowsMusicHelper(Path directory,byte[] expectedBytes)throws IOException {
        this.directory=Objects.requireNonNull(directory).toAbsolutePath().normalize();
        this.expectedBytes=expectedBytes.clone();
        this.expectedHash=sha256(this.expectedBytes);
    }

    @Override public MusicBridgeSupervisor.Launch start(List<String> command)throws IOException {
        Objects.requireNonNull(command);
        if(command.isEmpty())throw new IOException("HELPER_COMMAND");
        var files=new ManagedFileAccess(directory);
        ManagedFileAccess.GuardedDirectory parent=null;
        ManagedFileAccess.GuardedFile verified=null;
        FileIdentity created=null;
        String leaf="music-"+expectedHash+"-"+UUID.randomUUID()+".exe";
        try{
            parent=files.pin(directory,true);
            try(var output=parent.createNew(leaf)){
                var source=ByteBuffer.wrap(expectedBytes);
                while(source.hasRemaining())output.channel().write(source);
                output.force();
                created=output.identity(expectedBytes.length,()->false);
            }
            verified=parent.openRead(leaf);
            FileIdentity actual=verified.identity(expectedBytes.length,()->false);
            if(!created.matches(actual)||actual.size()!=expectedBytes.length||!MessageDigest.isEqual(HexFormat.of().parseHex(expectedHash),HexFormat.of().parseHex(actual.sha256())))throw new IOException("HELPER_IDENTITY");
            var guardedCommand=new ArrayList<>(command);
            guardedCommand.set(0,verified.path().toAbsolutePath().normalize().toString());
            Process process=new ProcessBuilder(guardedCommand).start();
            return new MusicBridgeSupervisor.Launch(process,new Lease(parent,verified,actual,leaf));
        }catch(IOException|RuntimeException|Error failure){
            cleanup(parent,verified,created,leaf,failure);
            throw failure;
        }
    }

    private static String sha256(byte[] bytes)throws IOException {
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}
        catch(NoSuchAlgorithmException impossible){throw new IOException(impossible);}
    }

    private static void cleanup(ManagedFileAccess.GuardedDirectory parent,ManagedFileAccess.GuardedFile file,FileIdentity identity,String leaf,Throwable failure){
        boolean fileClosed=file==null;
        if(file!=null)try{file.close();fileClosed=true;}catch(IOException close){failure.addSuppressed(close);}
        if(parent!=null&&fileClosed&&identity!=null)try{parent.delete(leaf,identity,identity.size(),()->false);}catch(IOException close){failure.addSuppressed(close);}
        if(parent!=null)try{parent.close();}catch(IOException close){failure.addSuppressed(close);}
    }

    private static final class Lease implements AutoCloseable {
        private final ManagedFileAccess.GuardedDirectory parent;
        private final ManagedFileAccess.GuardedFile file;
        private final FileIdentity identity;
        private final String leaf;
        private boolean closed;
        private Lease(ManagedFileAccess.GuardedDirectory parent,ManagedFileAccess.GuardedFile file,FileIdentity identity,String leaf){this.parent=parent;this.file=file;this.identity=identity;this.leaf=leaf;}
        @Override public synchronized void close()throws IOException {
            if(closed)return;
            IOException failure=null;
            boolean fileClosed=false;
            try{file.close();fileClosed=true;}catch(IOException close){failure=close;}
            if(fileClosed)try{var deleted=parent.delete(leaf,identity,identity.size(),()->false);if(!deleted.deleted())throw new IOException("HELPER_DELETE_"+deleted.code());}catch(IOException close){if(failure==null)failure=close;else failure.addSuppressed(close);}
            try{parent.close();}catch(IOException close){if(failure==null)failure=close;else failure.addSuppressed(close);}
            if(failure!=null)throw failure;
            closed=true;
        }
    }
}
