package dev.expertpvp.replay.storage.library;

import dev.expertpvp.replay.storage.*;
import dev.expertpvp.replay.storage.fs.*;
import java.io.*;
import java.nio.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.util.*;
import java.util.function.Function;
import static dev.expertpvp.replay.storage.library.StorageModel.*;

/** Worker-only immutable revisions. Caller holds the stable catalog gate for a multi-entry transaction. */
final class RevisionCatalog {
    @FunctionalInterface interface Visitor<T> { void accept(T value)throws IOException; }
    @FunctionalInterface interface MeteredVisitor<T> { void accept(T value,long catalogBytes,int catalogFiles)throws IOException; }
    static final class Snapshot<T> implements AutoCloseable {
        private T value;private final ByteBudget.Reservation charge;private final long catalogBytes;private final int catalogFiles;
        Snapshot(T value,ByteBudget.Reservation charge,long catalogBytes,int catalogFiles){this.value=value;this.charge=charge;this.catalogBytes=catalogBytes;this.catalogFiles=catalogFiles;}
        T value(){if(value==null)throw new IllegalStateException("Catalog snapshot released");return value;}
        long catalogBytes(){value();return catalogBytes;}
        int catalogFiles(){value();return catalogFiles;}
        @Override public void close(){if(value!=null){value=null;charge.close();}}
    }
    private final Path root;
    private final ManagedFileAccess files;
    private final ByteBudget budget;
    RevisionCatalog(Path root,ManagedFileAccess files,ByteBudget budget){this.root=root;this.files=files;this.budget=budget;}
    private Path directory(boolean views,UUID id){return root.resolve(views?"matches":"catalog").resolve(id.toString());}
    private static long revision(Path leaf)throws IOException {
        String name=leaf.getFileName().toString();if(!name.matches("[0-9]{20}\\.json"))return 0;
        try{long revision=Long.parseLong(name.substring(0,20));if(revision<1)throw new NumberFormatException();return revision;}
        catch(NumberFormatException invalid){throw new IOException("CATALOG_REVISION_OVERFLOW",invalid);}
    }
    private long latest(ManagedFileAccess.GuardedDirectory guard)throws IOException {
        long latest=0;
        try(var children=Files.newDirectoryStream(guard.path())){for(Path path:children){if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Catalog scan cancelled");latest=Math.max(latest,revision(path));}}
        return latest;
    }
    private static String leaf(long revision){return String.format(Locale.ROOT,"%020d.json",revision);}
    private static boolean pending(String name){return name.matches("[0-9]{20}\\.[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.pending");}
    private static boolean owned(String name){return name.matches("[0-9]{20}\\.json")||pending(name);}
    private record Usage(long latest,long bytes,int files){}
    private Usage usage(ManagedFileAccess.GuardedDirectory guard,int cap)throws IOException{
        long latest=0,bytes=0;int files=0;
        try(var children=Files.newDirectoryStream(guard.path())){for(Path path:children){
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Catalog scan cancelled");
            String name=path.getFileName().toString();long revision=revision(path);latest=Math.max(latest,revision);if(revision==0&&!pending(name))continue;
            try(var file=guard.openRead(name)){long length=file.channel().size();if(length>cap||revision>0&&length<1)throw new IOException("CATALOG_SIZE_LIMIT");bytes=Math.addExact(bytes,length);files=Math.addExact(files,1);}
        }}
        return new Usage(latest,bytes,files);
    }
    Snapshot<Recording> recording(UUID id)throws IOException {return read(false,id,CatalogCodec.RECORDING_BYTES,CatalogCodec::recording);}
    Snapshot<View> view(UUID id)throws IOException {return read(true,id,CatalogCodec.VIEW_BYTES,CatalogCodec::view);}
    private <T> Snapshot<T> read(boolean views,UUID id,int cap,Function<String,T> decode)throws IOException {
        ManagedFileAccess.GuardedDirectory opened;
        try{opened=files.pin(directory(views,id),false);}catch(ManagedFsException missing){if(missing.code()==ManagedFileAccess.Code.NOT_FOUND)return null;throw missing;}
        try(var guard=opened){
            Usage usage=usage(guard,cap);long revision=usage.latest();if(revision==0)return null;
            try(var file=guard.openRead(leaf(revision))){
                long length=file.channel().size();if(length<1||length>cap)throw new IOException("CATALOG_SIZE_LIMIT");
                var charge=budget.reserve(Math.addExact(Math.multiplyExact(length,12),65536));
                try{
                    byte[] bytes=new byte[(int)length];ByteBuffer buffer=ByteBuffer.wrap(bytes);int stalls=0;
                    while(buffer.hasRemaining()){int read=file.channel().read(buffer);if(read<0)throw new EOFException("Catalog shortened");if(read==0&&++stalls>16)throw new IOException("Catalog read stalled");if(read>0)stalls=0;}
                    if(file.channel().size()!=length)throw new IOException("CATALOG_CHANGED");
                    String text=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
                    T value=decode.apply(text);
                    if(value instanceof Recording record&&(!record.id().equals(id)||record.revision()!=revision)||value instanceof View view&&(!view.id().equals(id)||view.revision()!=revision))throw new IOException("CATALOG_FILENAME_ID_MISMATCH");
                    if(!file.closeReceipt().confirmed())throw new IOException("CATALOG_CLOSE_UNCERTAIN");
                    if(!guard.closeReceipt().confirmed())throw new IOException("CATALOG_DIRECTORY_CLOSE_UNCERTAIN");
                    return new Snapshot<>(value,charge,usage.bytes(),usage.files());
                }catch(IOException|RuntimeException failure){charge.close();if(failure instanceof IOException io)throw io;throw new IOException("CATALOG_INVALID_HIGHEST_REVISION",failure);}
            }
        }
    }
    void write(Recording record,long previous)throws IOException {write(false,record.id(),record.revision(),previous,CatalogCodec.RECORDING_BYTES,()->CatalogCodec.encode(record));}
    void write(View view,long previous)throws IOException {write(true,view.id(),view.revision(),previous,CatalogCodec.VIEW_BYTES,()->CatalogCodec.encode(view));}
    @FunctionalInterface private interface Encoder {byte[] encode();}
    private void write(boolean views,UUID id,long revision,long previous,int cap,Encoder encoder)throws IOException {
        if(previous<0||revision!=Math.addExact(previous,1))throw new IOException("CATALOG_STALE_REVISION");
        try(var charge=budget.reserve(12L*cap+65536);var directory=files.pin(directory(views,id),true)){
            if(latest(directory)!=previous)throw new IOException("CATALOG_STALE_REVISION");
            // A failed prior post-publication cleanup cannot admit another revision until the history is bounded again.
            compact(directory,previous,cap);
            byte[] bytes;
            try{bytes=encoder.encode();}catch(IllegalArgumentException invalid){throw new IOException("CATALOG_ENCODING",invalid);}
            String pending=String.format(Locale.ROOT,"%020d.%s.pending",revision,UUID.randomUUID());FileIdentity identity;
            try(var file=directory.createNew(pending)){
                ByteBuffer content=ByteBuffer.wrap(bytes);int stalls=0;
                while(content.hasRemaining()){int written=file.channel().write(content);if(written==0&&++stalls>16)throw new IOException("Catalog write stalled");if(written>0)stalls=0;}
                file.force();identity=file.identity(cap,()->false);if(!file.closeReceipt().confirmed())throw new IOException("CATALOG_CLOSE_UNCERTAIN");
            }
            var result=directory.move(pending,directory,leaf(revision),identity,null);
            if(!result.confirmed())throw new IOException("CATALOG_PUBLICATION_UNCONFIRMED: "+result.code());
            // Publication is already durable. Failure here leaves at most the previous and current revisions;
            // the mandatory pre-publication compaction above prevents a third revision from being admitted.
            try{compact(directory,revision,cap);}catch(IOException boundedCleanupPending){/* Retried before the next publication. */}
        }
    }
    private void compact(ManagedFileAccess.GuardedDirectory directory,long keep,int cap)throws IOException {
        boolean removed;
        do{
            removed=false;
            try(var children=Files.newDirectoryStream(directory.path())){for(Path path:children){if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Catalog compaction cancelled");String name=path.getFileName().toString();long revision=revision(path);if(!pending(name)&&(revision==0||revision==keep))continue;var identity=directory.identity(name,cap,()->false);var deleted=directory.delete(name,identity,cap,()->false);if(!deleted.deleted())throw new IOException("CATALOG_COMPACTION_PENDING: "+deleted.code());removed=true;}}
        }while(removed);
    }
    boolean retire(Recording record)throws IOException {
        if(!record.deleteRequested()||record.publication()!=Publication.INVALID||!record.files().isEmpty()||!record.reason().equals("DELETED"))throw new IOException("CATALOG_RECORDING_NOT_TERMINAL");
        return retire(false,record.id(),record.revision(),CatalogCodec.RECORDING_BYTES);
    }
    boolean retire(View view)throws IOException {
        if(!view.deleteRequested()||!terminal(view))throw new IOException("CATALOG_VIEW_NOT_TERMINAL");
        return retire(true,view.id(),view.revision(),CatalogCodec.VIEW_BYTES);
    }
    private boolean retire(boolean views,UUID id,long expected,int cap)throws IOException {
        ManagedFileAccess.GuardedDirectory opened;
        try{opened=files.pinForRetirement(directory(views,id));}catch(ManagedFsException missing){if(missing.code()==ManagedFileAccess.Code.NOT_FOUND)return true;throw missing;}
        try(var directory=opened){
            long actual=latest(directory);if(actual!=expected&&actual!=0)throw new IOException("CATALOG_STALE_RETIREMENT");
            // Keep the terminal revision recoverable until every older/stale leaf is gone.
            compact(directory,expected,cap);
            try(var children=Files.newDirectoryStream(directory.path())){for(Path path:children)if(!owned(path.getFileName().toString()))throw new IOException("CATALOG_FOREIGN_LEAF");}
            if(actual==expected){String name=leaf(expected);var identity=directory.identity(name,cap,()->false);var deleted=directory.delete(name,identity,cap,()->false);if(!deleted.deleted())return false;}
            return directory.deleteEmpty().deleted();
        }
    }
    private boolean retireUnpublished(boolean views,UUID id,int cap)throws IOException {
        ManagedFileAccess.GuardedDirectory opened;
        try{opened=files.pinForRetirement(directory(views,id));}catch(ManagedFsException missing){if(missing.code()==ManagedFileAccess.Code.NOT_FOUND)return true;throw missing;}
        try(var directory=opened){
            if(latest(directory)!=0)return false;
            compact(directory,0,cap);
            try(var children=Files.newDirectoryStream(directory.path())){for(Path path:children)if(!owned(path.getFileName().toString()))throw new IOException("CATALOG_FOREIGN_LEAF");}
            return directory.deleteEmpty().deleted();
        }
    }
    private void ids(boolean views,Visitor<UUID> visitor)throws IOException {
        ManagedFileAccess.GuardedDirectory opened;
        try{opened=files.pin(root.resolve(views?"matches":"catalog"),false);}catch(ManagedFsException missing){if(missing.code()==ManagedFileAccess.Code.NOT_FOUND)return;throw missing;}
        try(var guard=opened;var entries=Files.newDirectoryStream(guard.path())){
            for(Path child:entries){
                if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Catalog listing cancelled");
                String name=child.getFileName().toString();UUID id;
                try{id=UUID.fromString(name);if(!id.toString().equals(name))continue;}catch(IllegalArgumentException foreign){continue;}
                visitor.accept(id);
            }
        }
    }
    void recordings(Visitor<Recording> visitor)throws IOException {ids(false,id->{try(var value=recording(id)){if(value!=null)visitor.accept(value.value());else retireUnpublished(false,id,CatalogCodec.RECORDING_BYTES);}});}
    void views(Visitor<View> visitor)throws IOException {ids(true,id->{try(var value=view(id)){if(value!=null)visitor.accept(value.value());else retireUnpublished(true,id,CatalogCodec.VIEW_BYTES);}});}
    void recordingsMetered(MeteredVisitor<Recording> visitor)throws IOException {ids(false,id->{try(var value=recording(id)){if(value!=null)visitor.accept(value.value(),value.catalogBytes(),value.catalogFiles());else retireUnpublished(false,id,CatalogCodec.RECORDING_BYTES);}});}
    void viewsMetered(MeteredVisitor<View> visitor)throws IOException {ids(true,id->{try(var value=view(id)){if(value!=null)visitor.accept(value.value(),value.catalogBytes(),value.catalogFiles());else retireUnpublished(true,id,CatalogCodec.VIEW_BYTES);}});}
    static boolean terminal(View view){return view.reason().equals("DELETED")||view.reason().equals("REPLAY_REFERENCE_REMOVED");}
    Page<ViewSummary> page(UUID after)throws IOException {
        var selected=new TreeMap<String,UUID>();String cursor=after==null?"":after.toString();boolean[] more={false};
        ids(true,id->{String key=id.toString();if(key.compareTo(cursor)<=0)return;selected.put(key,id);if(selected.size()>64){selected.pollLastEntry();more[0]=true;}});
        var result=new ArrayList<ViewSummary>();
        for(UUID id:selected.values())try(var snapshot=view(id)){if(snapshot!=null&&!terminal(snapshot.value()))result.add(CatalogCodec.summarize(snapshot.value()));else if(snapshot==null)retireUnpublished(true,id,CatalogCodec.VIEW_BYTES);}
        return new Page<>(result,selected.isEmpty()?after:selected.lastEntry().getValue(),more[0]);
    }
}
