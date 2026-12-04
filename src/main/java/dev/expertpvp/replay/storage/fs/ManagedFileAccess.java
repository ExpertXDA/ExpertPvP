package dev.expertpvp.replay.storage.fs;

import com.sun.jna.*;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.ptr.LongByReference;
import com.sun.jna.win32.StdCallLibrary;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.function.BooleanSupplier;

/**
 * Worker-side local Windows handle protection. Constructor does no IO/native load.
 * Directory path() is ONLY for non-destructive IO while its guard remains live;
 * destructive NIO/path unlink/replace is forbidden. No executor or OS settings changes.
 */
public final class ManagedFileAccess {
    public static final int SCRATCH_BYTES=65536,MAX_HANDLES=2048,MAX_ANCESTORS=128;
    public static final long MAX_FILE_BYTES=2_147_483_648L;
    public enum Code {OK,MOVED,DELETE_PENDING,CLOSE_UNCERTAIN,BUSY,UNSUPPORTED,UNSAFE_PATH,REPARSE_POINT,HARD_LINK,IDENTITY_MISMATCH,SIZE_LIMIT,CANCELLED,ALREADY_EXISTS,NOT_FOUND,ACCESS_DENIED,IO_FAILED,ADMISSION_LIMIT}
    public enum Operation {BEFORE_OPEN,AFTER_OPEN,AFTER_DIRECTORY_PIN,AFTER_IDENTITY,BEFORE_DELETE,AFTER_DELETE_REQUEST,BEFORE_MOVE,AFTER_MOVE,BEFORE_CLOSE,BEFORE_FORCE}
    @FunctionalInterface public interface FaultHook {void at(Operation operation,Path path)throws IOException;FaultHook NONE=(operation,path)->{};}
    public record CloseReceipt(Code code,int remainingHandles,List<String> pending){public CloseReceipt{pending=List.copyOf(pending);}public boolean confirmed(){return code==Code.OK&&remainingHandles==0;}}
    public record DeleteReceipt(Code code,boolean dispositionRequested,boolean absenceConfirmed,FileIdentity identity,CloseReceipt close){public boolean deleted(){return code==Code.OK&&dispositionRequested&&absenceConfirmed&&close.confirmed();}}
    public record DirectoryIdentity(String volumeSerial,String fileId,String finalPath){public DirectoryIdentity{Objects.requireNonNull(volumeSerial);Objects.requireNonNull(fileId);Objects.requireNonNull(finalPath);}}
    public record DirectoryDeleteReceipt(Code code,boolean dispositionRequested,boolean absenceConfirmed,DirectoryIdentity identity,CloseReceipt close){public boolean deleted(){return code==Code.OK&&dispositionRequested&&absenceConfirmed&&close.confirmed();}}
    public record MoveReceipt(Code code,boolean moved,FileIdentity identity,CloseReceipt close){public boolean confirmed(){return code==Code.MOVED&&moved&&close.confirmed();}}
    public record Diagnostics(boolean supported,int liveHandles,int uncertainHandles,int activeDirectories,boolean scratchAllocated){}
    private interface Api extends StdCallLibrary {
        Pointer CreateFileW(WString path,int access,int share,Pointer security,int disposition,int flags,Pointer template);
        boolean CreateDirectoryW(WString path,Pointer security);
        boolean CloseHandle(Pointer handle);
        boolean GetFileInformationByHandleEx(Pointer handle,int info,Pointer result,int bytes);
        int GetFinalPathNameByHandleW(Pointer handle,char[] result,int chars,int flags);
        boolean SetFileInformationByHandle(Pointer handle,int info,Pointer value,int bytes);
        boolean ReadFile(Pointer handle,byte[] bytes,int count,IntByReference read,Pointer overlapped);
        boolean WriteFile(Pointer handle,byte[] bytes,int count,IntByReference written,Pointer overlapped);
        boolean SetFilePointerEx(Pointer handle,long position,LongByReference actual,int origin);
        boolean SetEndOfFile(Pointer handle);
        boolean FlushFileBuffers(Pointer handle);
        int GetFileAttributesW(WString path);
        int GetDriveTypeW(WString path);
    }
    private static final class NativeApi {static final Api INSTANCE=Native.load("kernel32",Api.class);}
    private static final int READ_ATTRIBUTES=0x80,GENERIC_READ=0x80000000,GENERIC_WRITE=0x40000000,DELETE=0x10000;
    private static final int SHARE_READ=1,SHARE_WRITE=2,OPEN_EXISTING=3,CREATE_NEW=1,BACKUP=0x02000000,OPEN_REPARSE=0x00200000;
    private static final int DIRECTORY=0x10,REPARSE=0x400,DEVICE=0x40;
    private final Path root;
    private final boolean readOnly;
    private final FaultHook faults;
    private final Set<NativeHandle> live=Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<GuardedDirectory> directories=Collections.newSetFromMap(new IdentityHashMap<>());
    private final Object scratchLock=new Object();
    private volatile byte[] scratch;
    public ManagedFileAccess(Path managedRoot){this(managedRoot,FaultHook.NONE,false);}
    public ManagedFileAccess(Path managedRoot,FaultHook faults){this(managedRoot,faults,false);}
    public static ManagedFileAccess readOnly(Path explicitlySelectedParent){return new ManagedFileAccess(explicitlySelectedParent,FaultHook.NONE,true);}
    private ManagedFileAccess(Path managedRoot,FaultHook faults,boolean readOnly){
        Objects.requireNonNull(managedRoot);this.faults=Objects.requireNonNull(faults);
        for(Path part:managedRoot)if(part.toString().equals("..")||part.toString().equals("."))throw new IllegalArgumentException("Managed root must not traverse parents");
        root=managedRoot.toAbsolutePath().normalize();this.readOnly=readOnly;
    }
    public static boolean supported(){return System.getProperty("os.name","").startsWith("Windows")&&System.getProperty("sun.arch.data.model","").equals("64");}
    public Path root(){return root;}
    public boolean readOnly(){return readOnly;}
    public synchronized Diagnostics diagnostics(){int uncertain=0;for(var handle:live)if(handle.uncertain)uncertain++;return new Diagnostics(supported(),live.size(),uncertain,directories.size(),scratch!=null);}
    private byte[] scratch(){if(scratch==null)scratch=new byte[SCRATCH_BYTES];return scratch;}
    private Api api()throws ManagedFsException{if(!supported())throw new ManagedFsException(Code.UNSUPPORTED,"Strong managed file access requires64-bit Windows");try{return NativeApi.INSTANCE;}catch(LinkageError|RuntimeException failure){throw new ManagedFsException(Code.UNSUPPORTED,0,"Windows native API unavailable",failure);}}
    private static ManagedFsException nativeFailure(String operation){int error=Native.getLastError();Code code=switch(error){case 2,3->Code.NOT_FOUND;case 5->Code.ACCESS_DENIED;case 32,33->Code.BUSY;case 80,183->Code.ALREADY_EXISTS;case 50->Code.UNSUPPORTED;default->Code.IO_FAILED;};return new ManagedFsException(code,error,operation+" failed: Win32="+error,null);}
    private static void check(boolean ok,String operation)throws ManagedFsException{if(!ok)throw nativeFailure(operation);}
    /** Win32 Unicode extended DOS form; never admit UNC, device namespaces or change OS policy. */
    private static String nativeLocalPath(Path path)throws ManagedFsException {
        String absolute=path.toAbsolutePath().normalize().toString();
        if(!absolute.matches("[A-Za-z]:\\\\.*"))throw new ManagedFsException(Code.UNSAFE_PATH,"Only canonical absolute local-drive API paths are admitted");
        return "\\\\?\\"+absolute;
    }
    private static void cancelled(BooleanSupplier cancellation)throws ManagedFsException{if(cancellation.getAsBoolean()||Thread.currentThread().isInterrupted())throw new ManagedFsException(Code.CANCELLED,"Guarded operation cancelled");}
    public static String validateLeaf(String leaf){
        Objects.requireNonNull(leaf);String stem=leaf.contains(".")?leaf.substring(0,leaf.indexOf('.')):leaf;
        if(leaf.isEmpty()||leaf.length()>255||leaf.equals(".")||leaf.equals("..")||leaf.endsWith(".")||leaf.endsWith(" ")||leaf.chars().anyMatch(c->c<32||"\\/:*?\"<>|".indexOf(c)>=0)||stem.toUpperCase(Locale.ROOT).matches("CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9]")||!StandardCharsets.UTF_8.newEncoder().canEncode(leaf))throw new IllegalArgumentException("Unsafe managed leaf");return leaf;
    }
    private Path scoped(Path directory)throws ManagedFsException{
        for(Path part:directory)validateLeaf(part.toString());Path absolute=directory.toAbsolutePath().normalize();
        if(!absolute.startsWith(root)||!absolute.toString().matches("[A-Za-z]:\\\\.*"))throw new ManagedFsException(Code.UNSAFE_PATH,"Guarded directory is outside the managed local root");return absolute;
    }
    private final class NativeHandle {
        final Path path;volatile Pointer pointer;volatile boolean uncertain;String closeFailure="";
        NativeHandle(Path path,Pointer pointer){this.path=path;this.pointer=pointer;}
        synchronized boolean release(){
            if(pointer==null)return true;
            try{faults.at(Operation.BEFORE_CLOSE,path);if(!api().CloseHandle(pointer)){uncertain=true;closeFailure="Win32="+Native.getLastError();return false;}pointer=null;uncertain=false;synchronized(ManagedFileAccess.this){live.remove(this);}return true;}
            catch(IOException|RuntimeException failure){uncertain=true;closeFailure=failure.toString();return false;}
        }
    }
    private NativeHandle open(Path path,int access,int share,int disposition,int flags)throws IOException{
        Api windows=api();faults.at(Operation.BEFORE_OPEN,path);
        NativeHandle handle;
        synchronized(this){if(live.size()>=MAX_HANDLES)throw new ManagedFsException(Code.ADMISSION_LIMIT,"Native managed handle cap");
            Pointer pointer=windows.CreateFileW(new WString(nativeLocalPath(path)),access,share,null,disposition,flags,null);
            if(pointer==null||Pointer.nativeValue(pointer)==-1L)throw nativeFailure("CreateFileW");handle=new NativeHandle(path,pointer);live.add(handle);}
        try{faults.at(Operation.AFTER_OPEN,path);return handle;}catch(IOException|RuntimeException failure){if(!handle.release())failure.addSuppressed(new ManagedFsException(Code.CLOSE_UNCERTAIN,"Failed open cleanup retained a native handle"));throw failure;}
    }
    private record NativeIdentity(String volume,String id,String finalPath,long size,int links,boolean directory,boolean deletePending){}
    private NativeIdentity metadata(NativeHandle handle,boolean expectDirectory)throws IOException{
        Api windows=api();if(handle.pointer==null)throw new ClosedChannelException();
        try(Memory attrs=new Memory(8);Memory id=new Memory(24);Memory standard=new Memory(24)){
            check(windows.GetFileInformationByHandleEx(handle.pointer,9,attrs,8),"GetFileInformationByHandleEx(attributes)");int flags=attrs.getInt(0);
            if((flags&REPARSE)!=0)throw new ManagedFsException(Code.REPARSE_POINT,"Reparse entries are forbidden");
            if((flags&DEVICE)!=0||((flags&DIRECTORY)!=0)!=expectDirectory)throw new ManagedFsException(Code.UNSAFE_PATH,"Unexpected guarded file type");
            check(windows.GetFileInformationByHandleEx(handle.pointer,18,id,24),"GetFileInformationByHandleEx(fileId)");
            check(windows.GetFileInformationByHandleEx(handle.pointer,1,standard,24),"GetFileInformationByHandleEx(standard)");
            long size=standard.getLong(8);int links=standard.getInt(16);if(size<0)throw new ManagedFsException(Code.SIZE_LIMIT,"Invalid native file size");
            if(!expectDirectory&&links!=1)throw new ManagedFsException(Code.HARD_LINK,"Guarded leaves require exactly one hard link");
            char[] path=new char[4096];int chars=windows.GetFinalPathNameByHandleW(handle.pointer,path,path.length,1);
            if(chars==0)throw nativeFailure("GetFinalPathNameByHandleW");if(chars>=path.length)throw new ManagedFsException(Code.UNSAFE_PATH,"Native final path exceeds cap");
            String actual=new String(path,0,chars);if(!actual.startsWith("\\\\?\\Volume{"))throw new ManagedFsException(Code.UNSUPPORTED,"A local volume GUID path is required");
            return new NativeIdentity(String.format(Locale.ROOT,"%016x",id.getLong(0)),HexFormat.of().formatHex(id.getByteArray(8,16)),actual,size,links,expectDirectory,standard.getByte(20)!=0);
        }
    }
    private static String childFinal(String parent,String leaf){return parent.endsWith("\\")?parent+leaf:parent+"\\"+leaf;}
    private static boolean samePath(String a,String b){return a.equalsIgnoreCase(b);}
    private CloseReceipt closeHandles(List<NativeHandle> handles){List<String> pending=new ArrayList<>();for(int i=handles.size()-1;i>=0;i--){var h=handles.get(i);if(!h.release())pending.add((h.path.getFileName()==null?h.path.toString():h.path.getFileName().toString())+": "+h.closeFailure);}return new CloseReceipt(pending.isEmpty()?Code.OK:Code.CLOSE_UNCERTAIN,pending.size(),pending);}
    public CloseReceipt retryUncertainClosures(){List<NativeHandle> handles;synchronized(this){handles=live.stream().filter(handle->handle.uncertain).toList();}return closeHandles(handles);}
    /** Retry only previously requested closes. Live read/write permits are never retired here. */
    public CloseReceipt retryPendingCloses(){
        List<GuardedDirectory> all;synchronized(this){all=List.copyOf(directories);}
        for(var directory:all){List<GuardedFile> files;synchronized(directory){files=directory.children.stream().filter(file->file.closeRequested).toList();}for(var file:files)file.closeReceipt();}
        List<GuardedDirectory> pending=all.stream().filter(directory->directory.closeRequested).toList();
        for(var directory:pending)directory.closeReceipt();
        retryUncertainClosures();
        // A global native retry may have closed the pointer of a failed TWR child.
        // Retire its Java owner too, without closing any still-active child.
        for(var directory:pending)directory.closeReceipt();
        List<String> remaining=new ArrayList<>();int count=0;
        synchronized(this){for(var handle:live)if(handle.uncertain){count++;remaining.add(handle.path.getFileName()+": "+handle.closeFailure);}for(var directory:directories)if(directory.closeRequested&&!directory.closed){count++;remaining.add(directory.path.getFileName()+": pending-directory-close");}}
        return new CloseReceipt(count==0?Code.OK:Code.CLOSE_UNCERTAIN,count,remaining);
    }
    public GuardedDirectory pin(Path directory,boolean createComponents)throws IOException{return pin(directory,createComponents,false);}
    /** Pins an existing non-root directory with the final native handle authorized for identity-safe empty retirement. */
    public GuardedDirectory pinForRetirement(Path directory)throws IOException{return pin(directory,false,true);}
    private GuardedDirectory pin(Path directory,boolean createComponents,boolean retirement)throws IOException{
        if(readOnly&&createComponents)throw new ManagedFsException(Code.UNSUPPORTED,"External read-only guards cannot create directories");
        Path absolute=scoped(Objects.requireNonNull(directory));Api windows=api();Path volume=absolute.getRoot();int drive=windows.GetDriveTypeW(new WString(volume.toString()));
        if(retirement&&(readOnly||absolute.equals(root)))throw new ManagedFsException(Code.UNSUPPORTED,"Managed root/read-only directory retirement is forbidden");
        if(drive!=2&&drive!=3&&drive!=6)throw new ManagedFsException(Code.UNSUPPORTED,"Only local volume roots are admitted");
        List<NativeHandle> pins=new ArrayList<>();Path current=volume;NativeIdentity previous=null;
        try{
            List<Path> chain=new ArrayList<>();chain.add(volume);for(Path component:absolute){current=current.resolve(component);chain.add(current);}
            if(chain.size()>MAX_ANCESTORS)throw new ManagedFsException(Code.ADMISSION_LIMIT,"Ancestry depth cap");
            for(Path part:chain){
                NativeHandle handle;
                int access=READ_ATTRIBUTES|(retirement&&part.equals(absolute)?DELETE:0);
                try{handle=open(part,access,SHARE_READ,OPEN_EXISTING,BACKUP|OPEN_REPARSE);}
                catch(ManagedFsException missing){if(!createComponents||missing.code()!=Code.NOT_FOUND||pins.isEmpty())throw missing;check(windows.CreateDirectoryW(new WString(nativeLocalPath(part)),null),"CreateDirectoryW");handle=open(part,access,SHARE_READ,OPEN_EXISTING,BACKUP|OPEN_REPARSE);}
                pins.add(handle);NativeIdentity actual=metadata(handle,true);
                if(previous==null&&actual.finalPath().indexOf('}')!=actual.finalPath().length()-2)throw new ManagedFsException(Code.UNSUPPORTED,"Drive aliases below the physical volume root are unsupported");
                if(previous!=null&&(!previous.volume().equals(actual.volume())||!samePath(actual.finalPath(),childFinal(previous.finalPath(),part.getFileName().toString()))))throw new ManagedFsException(Code.IDENTITY_MISMATCH,"Ancestry identity/final path changed");
                previous=actual;faults.at(Operation.AFTER_DIRECTORY_PIN,part);
            }
            GuardedDirectory result=new GuardedDirectory(absolute,pins,Objects.requireNonNull(previous),retirement);synchronized(this){directories.add(result);}return result;
        }catch(IOException|RuntimeException failure){CloseReceipt receipt=closeHandles(pins);if(!receipt.confirmed())failure.addSuppressed(new ManagedFsException(Code.CLOSE_UNCERTAIN,"Failed directory admission retains native handles"));throw failure;}
    }
    public final class GuardedDirectory implements AutoCloseable {
        private final Path path;private final List<NativeHandle> pins;private final NativeIdentity identity;private final boolean retirement;
        private final Set<GuardedFile> children=Collections.newSetFromMap(new IdentityHashMap<>());
        private volatile boolean closeRequested,closed;
        private GuardedDirectory(Path path,List<NativeHandle> pins,NativeIdentity identity,boolean retirement){this.path=path;this.pins=List.copyOf(pins);this.identity=identity;this.retirement=retirement;}
        private synchronized void live()throws IOException{if(closed||closeRequested)throw new ManagedFsException(Code.CLOSE_UNCERTAIN,"Directory guard is closing");NativeIdentity now=metadata(pins.getLast(),true);if(!identity.volume().equals(now.volume())||!identity.id().equals(now.id())||!samePath(identity.finalPath(),now.finalPath()))throw new ManagedFsException(Code.IDENTITY_MISMATCH,"Directory guard identity changed");}
        public synchronized DirectoryIdentity identity()throws IOException{live();return new DirectoryIdentity(identity.volume(),identity.id(),identity.finalPath());}
        /** Non-destructive FileChannel reads/CREATE_NEW/list/locks only; never path unlink/replace. */
        public Path path(){return path;}
        private GuardedFile openFile(String leaf,boolean create,boolean destructive)throws IOException{
            if(readOnly&&(create||destructive))throw new ManagedFsException(Code.UNSUPPORTED,"External source guard is read-only");
            validateLeaf(leaf);live();Path target=path.resolve(leaf);NativeHandle handle=open(target,GENERIC_READ|READ_ATTRIBUTES|(create?GENERIC_WRITE:0)|(destructive||create?DELETE:0),SHARE_READ,create?CREATE_NEW:OPEN_EXISTING,OPEN_REPARSE);
            try{NativeIdentity actual=metadata(handle,false);if(!actual.volume().equals(identity.volume())||!samePath(actual.finalPath(),childFinal(identity.finalPath(),leaf)))throw new ManagedFsException(Code.IDENTITY_MISMATCH,"Opened leaf escaped pinned parent");
                GuardedFile file=new GuardedFile(this,handle,actual,create);synchronized(this){children.add(file);}return file;
            }catch(IOException|RuntimeException failure){if(!handle.release())failure.addSuppressed(new ManagedFsException(Code.CLOSE_UNCERTAIN,"Failed file admission retains handle"));throw failure;}
        }
        public GuardedFile openRead(String leaf)throws IOException{return openFile(leaf,false,false);}
        public GuardedFile createNew(String leaf)throws IOException{return openFile(leaf,true,false);}
        public FileIdentity identity(String leaf,long maxBytes,BooleanSupplier cancellation)throws IOException{
            try(var file=openRead(leaf)){return file.identity(maxBytes,cancellation);}
        }
        public DeleteReceipt delete(String leaf,FileIdentity expected,long maxBytes,BooleanSupplier cancellation)throws IOException{
            Objects.requireNonNull(expected);GuardedFile file=openFile(leaf,false,true);FileIdentity actual=null;boolean requested=false;Code result=Code.OK;IOException failure=null;
            try{actual=file.identity(maxBytes,cancellation);if(!expected.matches(actual))throw new ManagedFsException(Code.IDENTITY_MISMATCH,"Delete source does not match the owned identity");cancelled(cancellation);faults.at(Operation.BEFORE_DELETE,file.handle.path);file.verifyStableLeaf();
                try(Memory info=new Memory(1)){info.setByte(0,(byte)1);check(api().SetFileInformationByHandle(file.handle.pointer,4,info,1),"SetFileInformationByHandle(delete)");requested=true;}
                faults.at(Operation.AFTER_DELETE_REQUEST,file.handle.path);
            }catch(IOException error){failure=error;result=error instanceof ManagedFsException managed?managed.code():Code.IO_FAILED;}
            CloseReceipt close=file.closeReceipt();if(!close.confirmed())return new DeleteReceipt(Code.CLOSE_UNCERTAIN,requested,false,actual,close);
            if(failure!=null&&!requested)throw failure;
            boolean absent=confirmedAbsent(path.resolve(leaf));return new DeleteReceipt(failure!=null?result:absent?Code.OK:Code.DELETE_PENDING,requested,absent,actual,close);
        }
        /** Delete only the exact empty child directory previously owned by the caller. */
        public DirectoryDeleteReceipt deleteEmptyDirectory(String leaf,DirectoryIdentity expected,BooleanSupplier cancellation)throws IOException{
            if(readOnly)throw new ManagedFsException(Code.UNSUPPORTED,"External source guard is read-only");Objects.requireNonNull(expected);validateLeaf(leaf);live();cancelled(cancellation);Path target=path.resolve(leaf);NativeHandle handle=open(target,READ_ATTRIBUTES|DELETE,SHARE_READ,OPEN_EXISTING,BACKUP|OPEN_REPARSE);DirectoryIdentity actual=null;boolean requested=false;Code result=Code.OK;IOException failure=null;
            try{NativeIdentity before=metadata(handle,true);actual=new DirectoryIdentity(before.volume(),before.id(),before.finalPath());if(!expected.volumeSerial().equals(before.volume())||!expected.fileId().equals(before.id())||!samePath(expected.finalPath(),before.finalPath())||!samePath(before.finalPath(),childFinal(identity.finalPath(),leaf)))throw new ManagedFsException(Code.IDENTITY_MISMATCH,"Delete directory does not match the owned identity");cancelled(cancellation);faults.at(Operation.BEFORE_DELETE,target);NativeIdentity stable=metadata(handle,true);if(!before.volume().equals(stable.volume())||!before.id().equals(stable.id())||!samePath(before.finalPath(),stable.finalPath()))throw new ManagedFsException(Code.IDENTITY_MISMATCH,"Guarded directory changed before deletion");
                try(Memory info=new Memory(1)){info.setByte(0,(byte)1);check(api().SetFileInformationByHandle(handle.pointer,4,info,1),"SetFileInformationByHandle(delete directory)");requested=true;}
                faults.at(Operation.AFTER_DELETE_REQUEST,target);
            }catch(IOException error){failure=error;result=error instanceof ManagedFsException managed?managed.code():Code.IO_FAILED;}
            CloseReceipt close=closeHandles(List.of(handle));if(!close.confirmed())return new DirectoryDeleteReceipt(Code.CLOSE_UNCERTAIN,requested,false,actual,close);
            if(failure!=null&&!requested)throw failure;
            boolean absent=confirmedAbsent(target);return new DirectoryDeleteReceipt(failure!=null?result:absent?Code.OK:Code.DELETE_PENDING,requested,absent,actual,close);
        }
        public DirectoryDeleteReceipt deleteEmptyDirectory(String leaf,BooleanSupplier cancellation)throws IOException{
            DirectoryIdentity expected;
            try(var child=ManagedFileAccess.this.pin(path.resolve(validateLeaf(leaf)),false)){expected=child.identity();}
            return deleteEmptyDirectory(leaf,expected,cancellation);
        }
        /** Retires only this exact pinned directory after callers have identity-deleted every owned leaf. */
        public synchronized DirectoryDeleteReceipt deleteEmpty()throws IOException{
            if(!retirement)throw new ManagedFsException(Code.UNSUPPORTED,"Directory was not pinned for retirement");
            live();if(!children.isEmpty())throw new ManagedFsException(Code.BUSY,"Directory has active file handles");
            NativeIdentity actual=metadata(pins.getLast(),true);
            if(!identity.volume().equals(actual.volume())||!identity.id().equals(actual.id())||!samePath(identity.finalPath(),actual.finalPath()))throw new ManagedFsException(Code.IDENTITY_MISMATCH,"Retirement directory identity changed");
            DirectoryIdentity retired=new DirectoryIdentity(actual.volume(),actual.id(),actual.finalPath());
            boolean requested=false;Code result=Code.OK;IOException failure=null;
            try{
                faults.at(Operation.BEFORE_DELETE,path);
                try(Memory info=new Memory(1)){info.setByte(0,(byte)1);check(api().SetFileInformationByHandle(pins.getLast().pointer,4,info,1),"SetFileInformationByHandle(directory delete)");requested=true;}
                faults.at(Operation.AFTER_DELETE_REQUEST,path);
            }catch(IOException error){failure=error;result=error instanceof ManagedFsException managed?managed.code():Code.IO_FAILED;}
            CloseReceipt close=closeReceipt();if(!close.confirmed())return new DirectoryDeleteReceipt(Code.CLOSE_UNCERTAIN,requested,false,retired,close);
            if(failure!=null&&!requested)throw failure;
            boolean absent=confirmedAbsent(path);return new DirectoryDeleteReceipt(failure!=null?result:absent?Code.OK:Code.DELETE_PENDING,requested,absent,retired,close);
        }
        /** Only non-replacing rename is supported. Existing destinations never get an unsafe CAS emulation. */
        public MoveReceipt move(String leaf,GuardedDirectory destination,String destinationLeaf,FileIdentity expected,FileIdentity expectedDestinationOrNull)throws IOException{
            if(expectedDestinationOrNull!=null)throw new ManagedFsException(Code.UNSUPPORTED,"Expected-destination replacement is unsupported; publish immutable revisions");
            Objects.requireNonNull(destination);Objects.requireNonNull(expected);validateLeaf(destinationLeaf);live();destination.live();
            if(ManagedFileAccess.this!=destination.owner())throw new ManagedFsException(Code.UNSAFE_PATH,"Move requires the same managed owner");
            GuardedFile file=openFile(leaf,false,true);boolean moved=false;FileIdentity after=null;IOException failure=null;
            try{FileIdentity source=file.identity(expected.size(),()->false);if(!expected.matches(source))throw new ManagedFsException(Code.IDENTITY_MISMATCH,"Move source changed");
                if(!source.volumeSerial().equals(destination.identity.volume()))throw new ManagedFsException(Code.UNSUPPORTED,"Move cannot cross local volumes");
                faults.at(Operation.BEFORE_MOVE,file.handle.path);file.verifyStableLeaf();destination.live();
                // SetFileInformationByHandle's common user-mode form takes RootDirectory=NULL
                // and an absolute destination. Every target ancestor remains pinned and verified.
                byte[] name=nativeLocalPath(destination.path.resolve(destinationLeaf)).getBytes(StandardCharsets.UTF_16LE);int rootOffset=Native.POINTER_SIZE==8?8:4,lengthOffset=rootOffset+Native.POINTER_SIZE,nameOffset=lengthOffset+4;
                try(Memory rename=new Memory(nameOffset+name.length+2L)){rename.clear();rename.setByte(0,(byte)0);rename.setPointer(rootOffset,null);rename.setInt(lengthOffset,name.length);rename.write(nameOffset,name,0,name.length);
                    check(api().SetFileInformationByHandle(file.handle.pointer,3,rename,(int)rename.size()),"SetFileInformationByHandle(non-replacing rename)");moved=true;}
                NativeIdentity nativeAfter=metadata(file.handle,false);if(!samePath(nativeAfter.finalPath(),childFinal(destination.identity.finalPath(),destinationLeaf))||!nativeAfter.id().equals(source.fileId())||!nativeAfter.volume().equals(source.volumeSerial()))throw new ManagedFsException(Code.IDENTITY_MISMATCH,"Renamed handle did not retain the expected identity");
                after=new FileIdentity(nativeAfter.volume(),nativeAfter.id(),nativeAfter.finalPath(),nativeAfter.size(),source.sha256(),nativeAfter.links());faults.at(Operation.AFTER_MOVE,destination.path.resolve(destinationLeaf));
            }catch(IOException error){failure=error;}
            CloseReceipt close=file.closeReceipt();if(!close.confirmed())return new MoveReceipt(Code.CLOSE_UNCERTAIN,moved,after,close);if(failure!=null){if(!moved)throw failure;return new MoveReceipt(failure instanceof ManagedFsException managed?managed.code():Code.IO_FAILED,true,after,close);}return new MoveReceipt(Code.MOVED,moved,after,close);
        }
        private ManagedFileAccess owner(){return ManagedFileAccess.this;}
        public synchronized CloseReceipt closeReceipt(){
            if(closed)return new CloseReceipt(Code.OK,0,List.of());closeRequested=true;
            for(var file:List.copyOf(children))if(file.closeRequested||file.handle.pointer==null)file.closeReceipt();
            if(!children.isEmpty())return new CloseReceipt(children.stream().anyMatch(file->file.handle.uncertain)?Code.CLOSE_UNCERTAIN:Code.BUSY,children.size(),List.of("active-file-handles"));
            CloseReceipt result=closeHandles(pins);if(result.confirmed()){closed=true;synchronized(ManagedFileAccess.this){directories.remove(this);}}return result;
        }
        @Override public void close()throws IOException{CloseReceipt result=closeReceipt();if(!result.confirmed())throw new ManagedFsException(result.code(),"Directory guard close not confirmed: "+result.pending());}
        public boolean absent(String leaf)throws IOException{validateLeaf(leaf);live();return confirmedAbsent(path.resolve(leaf));}
    }
    private boolean confirmedAbsent(Path path)throws IOException{
        int attributes=api().GetFileAttributesW(new WString(nativeLocalPath(path)));if(attributes!=-1)return false;int error=Native.getLastError();if(error==2||error==3)return true;throw nativeFailure("Confirm deleted entry absence");
    }
    public final class GuardedFile implements AutoCloseable {
        private final GuardedDirectory directory;private final NativeHandle handle;private final NativeIdentity initial;private final boolean writable;
        private long position;private boolean closed;private volatile boolean closeRequested;private final SeekableByteChannel channel=new FileChannelView();
        private GuardedFile(GuardedDirectory directory,NativeHandle handle,NativeIdentity initial,boolean writable){this.directory=directory;this.handle=handle;this.initial=initial;this.writable=writable;}
        private void live()throws IOException{if(closed||closeRequested||handle.pointer==null)throw new ClosedChannelException();}
        public Path path(){return handle.path;}
        public SeekableByteChannel channel(){return channel;}
        private void verifyStableLeaf()throws IOException{NativeIdentity now=metadata(handle,false);if(!initial.volume().equals(now.volume())||!initial.id().equals(now.id())||!samePath(initial.finalPath(),now.finalPath()))throw new ManagedFsException(Code.IDENTITY_MISMATCH,"Guarded leaf metadata changed");}
        public synchronized FileIdentity identity(long maxBytes,BooleanSupplier cancellation)throws IOException{
            Objects.requireNonNull(cancellation);live();cancelled(cancellation);NativeIdentity before=metadata(handle,false);
            if(maxBytes<0||maxBytes>MAX_FILE_BYTES||before.size()>maxBytes)throw new ManagedFsException(Code.SIZE_LIMIT,"Guarded source exceeds admitted byte limit");
            if(!before.volume().equals(initial.volume())||!before.id().equals(initial.id()))throw new ManagedFsException(Code.IDENTITY_MISMATCH,"Opened file identity changed");
            MessageDigest digest;try{digest=MessageDigest.getInstance("SHA-256");}catch(NoSuchAlgorithmException failure){throw new IOException(failure);}
            long consumed=0;
            synchronized(scratchLock){try{byte[] bytes=scratch();check(api().SetFilePointerEx(handle.pointer,0,null,0),"SetFilePointerEx(hash)");
                while(consumed<before.size()){cancelled(cancellation);int count=(int)Math.min(bytes.length,before.size()-consumed);IntByReference read=new IntByReference();check(api().ReadFile(handle.pointer,bytes,count,read,null),"ReadFile(hash)");int actual=read.getValue();if(actual<=0||actual>count)throw new ManagedFsException(Code.IO_FAILED,"Guarded hash read made invalid progress");digest.update(bytes,0,actual);consumed+=actual;}
            }finally{scratch=null;}
            }
            NativeIdentity after=metadata(handle,false);if(before.size()!=after.size()||!before.id().equals(after.id())||!before.volume().equals(after.volume())||!samePath(before.finalPath(),after.finalPath()))throw new ManagedFsException(Code.IDENTITY_MISMATCH,"File changed while hashing");
            FileIdentity result=new FileIdentity(after.volume(),after.id(),after.finalPath(),consumed,HexFormat.of().formatHex(digest.digest()),after.links());faults.at(Operation.AFTER_IDENTITY,handle.path);return result;
        }
        public synchronized void force()throws IOException{live();if(!writable)throw new NonWritableChannelException();faults.at(Operation.BEFORE_FORCE,handle.path);check(api().FlushFileBuffers(handle.pointer),"FlushFileBuffers");}
        public synchronized CloseReceipt closeReceipt(){
            if(closed)return new CloseReceipt(Code.OK,0,List.of());closeRequested=true;if(!handle.release())return new CloseReceipt(Code.CLOSE_UNCERTAIN,1,List.of(handle.path.getFileName()+": "+handle.closeFailure));
            closed=true;synchronized(directory){directory.children.remove(this);}return new CloseReceipt(Code.OK,0,List.of());
        }
        @Override public void close()throws IOException{CloseReceipt receipt=closeReceipt();if(!receipt.confirmed())throw new ManagedFsException(Code.CLOSE_UNCERTAIN,"File handle close not confirmed");}
        private final class FileChannelView implements SeekableByteChannel {
            public int read(ByteBuffer destination)throws IOException{synchronized(GuardedFile.this){live();if(!destination.hasRemaining())return 0;long size=metadata(handle,false).size();if(position>=size)return -1;
                synchronized(scratchLock){try{int count=(int)Math.min(Math.min(destination.remaining(),SCRATCH_BYTES),size-position);boolean ownArray=destination.hasArray()&&destination.arrayOffset()+destination.position()==0&&destination.array().length<=SCRATCH_BYTES;byte[] bytes=ownArray?destination.array():scratch();check(api().SetFilePointerEx(handle.pointer,position,null,0),"SetFilePointerEx(read)");IntByReference read=new IntByReference();check(api().ReadFile(handle.pointer,bytes,count,read,null),"ReadFile");int actual=read.getValue();if(actual<=0||actual>count)throw new ManagedFsException(Code.IO_FAILED,"Invalid guarded read progress");if(ownArray)destination.position(destination.position()+actual);else destination.put(bytes,0,actual);position+=actual;return actual;}finally{scratch=null;}}}}
            public int write(ByteBuffer source)throws IOException{synchronized(GuardedFile.this){live();if(!writable)throw new NonWritableChannelException();if(!source.hasRemaining())return 0;
                synchronized(scratchLock){try{int count=Math.min(source.remaining(),SCRATCH_BYTES);if(position>MAX_FILE_BYTES-count)throw new ManagedFsException(Code.SIZE_LIMIT,"Guarded write exceeds2GiB cap");boolean ownArray=source.hasArray()&&source.arrayOffset()+source.position()==0&&source.array().length<=SCRATCH_BYTES;byte[] bytes=ownArray?source.array():scratch();if(!ownArray){ByteBuffer copy=source.duplicate();copy.get(bytes,0,count);}check(api().SetFilePointerEx(handle.pointer,position,null,0),"SetFilePointerEx(write)");IntByReference written=new IntByReference();check(api().WriteFile(handle.pointer,bytes,count,written,null),"WriteFile");int actual=written.getValue();if(actual<=0||actual>count)throw new ManagedFsException(Code.IO_FAILED,"Invalid guarded write progress");source.position(source.position()+actual);position+=actual;return actual;}finally{scratch=null;}}}}
            public long position()throws IOException{synchronized(GuardedFile.this){live();return position;}}
            public SeekableByteChannel position(long next)throws IOException{synchronized(GuardedFile.this){live();if(next<0)throw new IllegalArgumentException("Negative position");position=next;return this;}}
            public long size()throws IOException{synchronized(GuardedFile.this){live();return metadata(handle,false).size();}}
            public SeekableByteChannel truncate(long size)throws IOException{synchronized(GuardedFile.this){live();if(!writable)throw new NonWritableChannelException();if(size<0)throw new IllegalArgumentException("Negative size");long current=metadata(handle,false).size();if(size<current){check(api().SetFilePointerEx(handle.pointer,size,null,0),"SetFilePointerEx(truncate)");check(api().SetEndOfFile(handle.pointer),"SetEndOfFile");position=Math.min(position,size);}return this;}}
            public boolean isOpen(){synchronized(GuardedFile.this){return !closed&&handle.pointer!=null;}}
            public void close()throws IOException{GuardedFile.this.close();}
        }
    }
}
