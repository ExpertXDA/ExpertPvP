package dev.expertpvp.replay.storage.library;

import com.sun.nio.file.ExtendedOpenOption;
import java.io.IOException;
import java.nio.channels.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;

/**
 * Nonblocking OS leases, multiplexed across service instances in this JVM.
 * The caller MUST keep its ManagedFileAccess parent/ancestor pins live until all dependent tokens close.
 * Lock leaves are stable, zero-content ownership objects: this class never unlinks or replaces them.
 * All IO belongs on the storage worker. Construction/diagnostics create no threads, directories or scans.
 */
public final class StorageLeaseRegistry {
    public enum Mode {READ,WRITE}
    public static final int MAX_TOKENS=512,MAX_ROOTS=64;
    private static final Object MONITOR=new Object();
    private static final Map<Path,RootState> ROOTS=new HashMap<>();
    private static int issuedTokens;
    @FunctionalInterface interface Opener {FileChannel open(Path path,Set<OpenOption> options)throws IOException;}
    @FunctionalInterface interface Closer {void close(Path path,FileChannel channel)throws IOException;}
    private final Opener opener;
    private final Closer closer;

    public StorageLeaseRegistry(){this((path,options)->FileChannel.open(path,options),(path,channel)->channel.close());}
    /** Package-private real-channel fault seam. It does not bypass lock acquisition or OS-close validation. */
    StorageLeaseRegistry(Opener opener,Closer closer){this.opener=Objects.requireNonNull(opener);this.closer=Objects.requireNonNull(closer);}

    public static final class LeaseException extends IOException {
        private final StorageModel.Code code;
        private Token retainedToken;private Gate retainedGate;
        private LeaseException(StorageModel.Code code,String message,Throwable cause){super(message,cause);this.code=code;}
        public StorageModel.Code code(){return code;}
        /** Failed admission still has an owner when cleanup of the newly opened channel was uncertain. */
        public Token retainedToken(){return retainedToken;}
        public Gate retainedGate(){return retainedGate;}
    }
    public record Diagnostics(int roots,int issuedTokens,int activeGates,int lockKeys,int closeUncertainKeys){}
    public Diagnostics diagnostics(){synchronized(MONITOR){int gates=0,keys=0,uncertain=0;for(var state:ROOTS.values()){
        if(state.gate!=null){gates++;if(state.gate.uncertain)uncertain++;}keys+=state.entries.size();for(var entry:state.entries.values())if(entry.uncertain)uncertain++;
    }return new Diagnostics(ROOTS.size(),issuedTokens,gates,keys,uncertain);}}

    private static final class RootState {
        final Path directory;final Map<String,Entry> entries=new HashMap<>();Entry gate;
        RootState(Path directory){this.directory=directory;}
    }
    private static final class Entry {
        final Path path;final FileChannel channel;final Closer closer;final Mode mode;FileLock lock;
        int references=1;boolean uncertain;
        Entry(Path path,FileChannel channel,Closer closer,Mode mode){this.path=path;this.channel=channel;this.closer=closer;this.mode=mode;}
    }

    /** Returns null for a live competing gate or exhausted root admission. No waiting/tryLock loop. */
    public Gate tryGate(Path pinnedLeaseDir)throws IOException{
        Path directory=directory(pinnedLeaseDir);
        synchronized(MONITOR){
            RootState state=ROOTS.get(directory);
            if(state==null){if(ROOTS.size()>=MAX_ROOTS)return null;state=new RootState(directory);ROOTS.put(directory,state);}
            if(state.gate!=null)return null;
            Entry entry=null;
            try{
                entry=open(directory.resolve("catalog.lock"),Mode.WRITE);state.gate=entry;
                if(!acquire(entry)){closePhysical(entry);state.gate=null;prune(state);return null;}
                return new Gate(this,state,entry);
            }catch(IOException|RuntimeException failure){
                if(entry!=null&&state.gate==entry&&!entry.uncertain){try{closePhysical(entry);state.gate=null;}catch(IOException cleanup){failure.addSuppressed(cleanup);}}
                prune(state);if(entry!=null&&entry.uncertain&&state.gate==entry){var retained=uncertain("Unissued catalog gate retains its failed-close ownership",failure);retained.retainedGate=new Gate(this,state,entry);throw retained;}throw failure;
            }
        }
    }

    public Token tryRecord(Gate gate,UUID recording,Mode mode)throws IOException{
        return token(gate,Objects.requireNonNull(recording),Objects.requireNonNull(mode),false);
    }
    public Token tryReview(Gate gate,UUID view)throws IOException{return token(gate,Objects.requireNonNull(view),Mode.READ,true);}
    /** Cleanup must retain this exclusive token through its catalog/delete commit under the same gate. */
    public Token probeExclusiveReview(Gate gate,UUID view)throws IOException{return token(gate,Objects.requireNonNull(view),Mode.WRITE,true);}

    private Token token(Gate gate,UUID id,Mode mode,boolean review)throws IOException{
        Objects.requireNonNull(gate);
        synchronized(MONITOR){
            gate.live(this);if(issuedTokens>=MAX_TOKENS)return null;
            String leaf=(review?"review-":"record-")+id+".lock";RootState state=gate.state;Entry entry=state.entries.get(leaf);
            if(entry!=null){
                if(entry.uncertain||entry.mode!=Mode.READ||mode!=Mode.READ)return null;
                if(!entry.channel.isOpen()||entry.lock==null||!entry.lock.isValid()){entry.uncertain=true;throw uncertain("Existing shared lease lost its OS-lock receipt",null);}
                entry.references++;issuedTokens++;return new Token(state,entry,id,mode,review);
            }
            try{
                entry=open(state.directory.resolve(leaf),mode);state.entries.put(leaf,entry);issuedTokens++;
                if(!acquire(entry)){closePhysical(entry);state.entries.remove(leaf);issuedTokens--;return null;}
                return new Token(state,entry,id,mode,review);
            }catch(IOException|RuntimeException failure){
                if(entry!=null&&state.entries.get(leaf)==entry&&!entry.uncertain){try{closePhysical(entry);state.entries.remove(leaf);issuedTokens--;}catch(IOException cleanup){failure.addSuppressed(cleanup);}}
                if(entry!=null&&entry.uncertain&&state.entries.get(leaf)==entry){var retained=uncertain("Unissued recording/review token retains its failed-close ownership",failure);retained.retainedToken=new Token(state,entry,id,mode,review);throw retained;}throw failure;
            }
        }
    }

    private Entry open(Path path,Mode mode)throws IOException{
        Set<OpenOption> options=new HashSet<>(List.of(StandardOpenOption.CREATE,StandardOpenOption.READ,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS));
        if(System.getProperty("os.name").startsWith("Windows"))options.add(ExtendedOpenOption.NOSHARE_DELETE);
        try{return new Entry(path,opener.open(path,Set.copyOf(options)),closer,mode);}
        catch(UnsupportedOperationException failure){throw new LeaseException(StorageModel.Code.UNSUPPORTED,"Required no-follow/share-delete lease options unavailable",failure);}
    }
    private static boolean acquire(Entry entry)throws IOException{
        try{entry.lock=entry.channel.tryLock(0,Long.MAX_VALUE,entry.mode==Mode.READ);}
        catch(OverlappingFileLockException busy){return false;}
        if(entry.lock==null)return false;
        if(entry.mode==Mode.READ&&!entry.lock.isShared())throw new LeaseException(StorageModel.Code.UNSUPPORTED,"Provider did not grant a genuine shared OS read lock",null);
        return true;
    }
    private static Path directory(Path supplied)throws IOException{
        Objects.requireNonNull(supplied);Path path=supplied.toAbsolutePath().normalize();
        if(!path.getFileSystem().equals(FileSystems.getDefault()))throw new LeaseException(StorageModel.Code.UNSUPPORTED,"Managed leases require the pinned default filesystem",null);
        BasicFileAttributes attributes=Files.readAttributes(path,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
        if(!attributes.isDirectory()||attributes.isSymbolicLink()||attributes.isOther())throw new LeaseException(StorageModel.Code.UNSAFE_PATH,"Pinned ordinary lease directory required",null);
        return path.toRealPath(LinkOption.NOFOLLOW_LINKS);
    }
    private static LeaseException uncertain(String message,Throwable cause){return new LeaseException(StorageModel.Code.CLOSE_UNCERTAIN,message,cause);}
    private static void closePhysical(Entry entry)throws IOException{
        if(entry.uncertain&&!entry.channel.isOpen())throw uncertain("A no-op close cannot confirm an earlier failed OS close",null);
        try{
            // Channel close owns release. Releasing FileLock first would remove protection before a failed close.
            entry.closer.close(entry.path,entry.channel);
            if(entry.channel.isOpen()||entry.lock!=null&&entry.lock.isValid())throw new IOException("OS lease channel/lock remains live after close");
        }catch(IOException|RuntimeException failure){entry.uncertain=true;throw uncertain("OS lease close was not confirmed; protection retained",failure);}
    }
    private static void prune(RootState state){if(state.gate==null&&state.entries.isEmpty())ROOTS.remove(state.directory,state);}

    public static final class Gate implements AutoCloseable {
        private final StorageLeaseRegistry owner;private final RootState state;private final Entry entry;private boolean closed;
        private Gate(StorageLeaseRegistry owner,RootState state,Entry entry){this.owner=owner;this.state=state;this.entry=entry;}
        private void live(StorageLeaseRegistry caller)throws IOException{
            if(owner!=caller||closed||entry.uncertain||state.gate!=entry||!entry.channel.isOpen()||entry.lock==null||!entry.lock.isValid())
                throw new LeaseException(StorageModel.Code.CLOSE_UNCERTAIN,"A live owned catalog gate is required",null);
        }
        public Path directory(){return state.directory;}
        public boolean confirmedClosed(){synchronized(MONITOR){return closed;}}
        public boolean closeUncertain(){synchronized(MONITOR){return entry.uncertain&&!closed;}}
        @Override public void close()throws IOException{synchronized(MONITOR){if(closed)return;closePhysical(entry);state.gate=null;closed=true;prune(state);}}
    }
    public static final class Token implements AutoCloseable {
        private final RootState state;private final Entry entry;private final UUID id;private final Mode mode;private final boolean review;private boolean closed;
        private Token(RootState state,Entry entry,UUID id,Mode mode,boolean review){this.state=state;this.entry=entry;this.id=id;this.mode=mode;this.review=review;}
        public UUID id(){return id;}public Mode mode(){return mode;}public boolean review(){return review;}
        public boolean confirmedClosed(){synchronized(MONITOR){return closed;}}
        public boolean closeUncertain(){synchronized(MONITOR){return entry.uncertain&&!closed;}}
        @Override public void close()throws IOException{synchronized(MONITOR){
            if(closed)return;
            if(entry.references>1){entry.references--;issuedTokens--;closed=true;return;}
            closePhysical(entry);state.entries.remove(entry.path.getFileName().toString(),entry);entry.references=0;issuedTokens--;closed=true;prune(state);
        }}
    }
}
