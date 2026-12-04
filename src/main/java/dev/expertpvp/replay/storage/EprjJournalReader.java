package dev.expertpvp.replay.storage;

import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.playback.*;
import java.io.*;
import java.nio.*;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import static dev.expertpvp.replay.model.EprjModel.*;

/** Read-only bounded journal scan, compact locators, lazy verified reads and explicit payload/page leases. */
public final class EprjJournalReader implements AutoCloseable {
    /** Trusted worker-side channel factory, including bounded read-only container slices. No channel injection into Minecraft. */
    @FunctionalInterface public interface ChannelOpener {FileChannel open(Path path)throws IOException;}
    /** A logical closed flag is not proof that an OS channel close succeeded. */
    @FunctionalInterface public interface CloseObserver {
        void closed(boolean physicalCloseConfirmed,IOException failure);
        CloseObserver NONE=(confirmed,failure)->{};
    }
    @FunctionalInterface public interface FrameVisitor {
        FrameVisitor NONE=(ordinal,location,frame)->{};
        void visit(int ordinal,EprjCompactIndex.FrameMeta location,Frame frame)throws IOException;
    }
    public record RecoveredPrefix(UUID recordingId,long bytes,String sha256) {
        public RecoveredPrefix {
            Objects.requireNonNull(recordingId);
            if(bytes<HEADER_BYTES||sha256==null||!sha256.matches("[0-9a-f]{64}"))throw new IllegalArgumentException("Invalid recovered copy proof");
        }
    }
    public enum Status {READY,RECOVERABLE}
    public record PrefixScan(long validEndOffset,CheckpointIndex lastGoodCheckpoint,String errorCode,String reason,int frameCount,long eventCount,boolean complete){}
    public record Telemetry(long fileBytes,long validEndOffset,int frameCount,long eventCount,long managedUsedBytes,long managedPeakBytes,
                            long compactMetadataBytes,long cachedPageBytes,int pinnedPages,String errorCode,String reason,boolean closed){}
    private final Path path;
    private final EprjLimits limits;
    private final ByteBudget budget;
    private final EprjDecodeBudget decodeBudget;
    private final BooleanSupplier cancelled;
    private final FrameVisitor scanVisitor;
    private final boolean chargeLeases;
    private FileChannel channel;
    private final CloseObserver closeObserver;
    private final long fileSize;
    private Header header;
    private EprjSemanticValidator validator;
    private Status status=Status.RECOVERABLE;
    private long validEnd=HEADER_BYTES,acceptedEvents,cachedPageBytes;
    private int acceptedFrames;
    private CheckpointIndex lastCheckpoint;
    private String errorCode="NO_FOOTER",reason="Journal has no complete footer";
    private boolean closed,physicalCloseConfirmed,closeReported,recoveredAuthorized,scanning=true;
    private CheckpointSeekIndex derivedSeekIndex;
    private ByteBudget.Reservation seekIndexReservation;
    private final LinkedHashMap<Long,PageEntry> pageCache=new LinkedHashMap<>(16,.75f,true);
    private static final class PageEntry {
        final SectionPage page;final long bytes;final ByteBudget.Reservation reservation;int pins;
        PageEntry(SectionPage page,long bytes,ByteBudget.Reservation reservation){this.page=page;this.bytes=bytes;this.reservation=reservation;}
    }
    public final class FrameLease implements AutoCloseable {
        private final Frame frame;private final ByteBudget.Account account;private boolean released;
        private FrameLease(Frame frame,ByteBudget.Account account){this.frame=frame;this.account=account;}
        public Frame frame(){if(released)throw new IllegalStateException("Frame lease is closed");return frame;}
        public long managedBytes(){return account.bytes();}
        public void close(){if(!released){released=true;account.close();}}
    }
    public final class PageLease implements AutoCloseable {
        private final PageEntry entry;private boolean released;
        private PageLease(PageEntry entry){this.entry=entry;entry.pins++;}
        public SectionPage page(){if(released)throw new IllegalStateException("Page lease is closed");return entry.page;}
        public void close(){synchronized(EprjJournalReader.this){if(released)return;released=true;entry.pins--;
            if(closed&&entry.pins==0)evict(entry.page.pageId(),entry);}}
    }
    public EprjJournalReader(Path path,EprjLimits limits)throws IOException{this(path,limits,new ByteBudget(limits.managedBytes()));}
    public EprjJournalReader(Path path,EprjLimits limits,ByteBudget budget)throws IOException{
        this(path,limits,budget,CloseObserver.NONE);
    }
    public EprjJournalReader(Path path,EprjLimits limits,ByteBudget budget,CloseObserver observer)throws IOException{
        this(path,limits,budget,input->FileChannel.open(input,StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS),observer);
    }
    public EprjJournalReader(Path path,EprjLimits limits,ByteBudget budget,ChannelOpener opener)throws IOException{
        this(path,limits,budget,opener,CloseObserver.NONE);
    }
    public EprjJournalReader(Path path,EprjLimits limits,ByteBudget budget,ChannelOpener opener,CloseObserver observer)throws IOException{
        this(path,limits,budget,opener,observer,EprjDecodeBudget.forReader(limits),()->false,FrameVisitor.NONE,false);
    }
    public EprjJournalReader(Path path,EprjLimits limits,ByteBudget budget,ChannelOpener opener,CloseObserver observer,
                             EprjDecodeBudget decodeBudget,BooleanSupplier cancelled,FrameVisitor scanVisitor)throws IOException{
        this(path,limits,budget,opener,observer,decodeBudget,cancelled,scanVisitor,true);
    }
    private EprjJournalReader(Path path,EprjLimits limits,ByteBudget budget,ChannelOpener opener,CloseObserver observer,
                              EprjDecodeBudget decodeBudget,BooleanSupplier cancelled,FrameVisitor scanVisitor,boolean chargeLeases)throws IOException{
        this.path=Objects.requireNonNull(path).toAbsolutePath().normalize();this.limits=Objects.requireNonNull(limits);this.budget=Objects.requireNonNull(budget);
        closeObserver=Objects.requireNonNull(observer);this.decodeBudget=Objects.requireNonNull(decodeBudget);this.cancelled=Objects.requireNonNull(cancelled);
        this.scanVisitor=Objects.requireNonNull(scanVisitor);this.chargeLeases=chargeLeases;
        try{
            if(budget.limit()>limits.managedBytes())throw new EprjException("MEMORY_LIMIT","Shared budget exceeds reader policy");
            if(!Files.isRegularFile(this.path,LinkOption.NOFOLLOW_LINKS))throw new EprjException("FILE_TYPE","Input is not an ordinary file");
            channel=opener.open(this.path);
            fileSize=channel.size();
            if(fileSize>limits.maxFileBytes())throw new EprjException("FILE_LIMIT","File exceeds admission policy");
            if(fileSize<HEADER_BYTES)throw new EprjException("HEADER","Truncated fixed file header");
            byte[] bytes=new byte[HEADER_BYTES];readExactly(0,bytes);header=EprjWire.decodeHeader(bytes);
            validator=new EprjSemanticValidator(limits,budget);scan(bytes);scanning=false;
        }catch(IOException|RuntimeException ex){
            if(validator!=null)try{validator.close();}catch(RuntimeException cleanup){ex.addSuppressed(cleanup);}
            try{closePhysicalChannel();}catch(IOException|RuntimeException cleanup){ex.addSuppressed(cleanup);}
            if(ex instanceof IOException io)throw io;throw new EprjException("INVALID_DATA","Reader rejected invalid input",ex);
        }
    }
    public static EprjJournalReader open(Path path,EprjLimits limits)throws IOException{return new EprjJournalReader(path,limits);}
    public static PrefixScan scanPrefix(Path path,EprjLimits limits,ByteBudget budget)throws IOException{
        try(var reader=new EprjJournalReader(path,limits,budget)){return reader.prefixScan();}
    }
    public static PrefixScan scanPrefix(Path path,EprjLimits limits)throws IOException{
        try(var reader=new EprjJournalReader(path,limits)){return reader.prefixScan();}
    }
    public Header header(){return header;}public Status status(){return status;}public int frameCount(){return acceptedFrames;}
    public long eventCount(){return acceptedEvents;}public ByteBudget budget(){return budget;}
    public PrefixScan prefixScan(){return new PrefixScan(validEnd,lastCheckpoint,errorCode,reason,acceptedFrames,acceptedEvents,status==Status.READY);}
    public synchronized List<EprjCompactIndex.FrameMeta> frames(){ensureOpenUnchecked();return validator.frames().view();}
    public synchronized List<CheckpointIndex> checkpointLocators(){ensureOpenUnchecked();return validator.checkpointLocators();}
    public synchronized Telemetry telemetry(){
        int pins=0;for(PageEntry entry:pageCache.values())if(entry.pins>0)pins++;
        return new Telemetry(fileSize,validEnd,acceptedFrames,acceptedEvents,budget.used(),budget.peak(),
            closed?0:validator.frames().metadataBytes(),cachedPageBytes,pins,errorCode,reason,closed);
    }
    private void scan(byte[] headerBytes)throws IOException{
        MessageDigest digest=sha256();digest.update(headerBytes);long offset=HEADER_BYTES;
        while(offset<fileSize){
            checkCancelled();
            if(acceptedFrames>=limits.maxFrames())throw new EprjException("FRAME_COUNT","Frame count cap");
            FrameHeader frameHeader;Frame frame;FrameLease acceptedLease;
            try{
                byte[] fixed=new byte[FRAME_HEADER_BYTES];
                if(fileSize-offset<FRAME_HEADER_BYTES)throw new EprjException("TRUNCATED_FRAME","Partial frame header");
                readExactly(offset,fixed);frameHeader=parseHeader(fixed,offset);FrameLease lease=readRaw(offset,fixed,frameHeader);
                try{
                    frame=lease.frame();
                    if(frame.type()==FrameType.FOOTER){
                        if(offset+frameHeader.encodedLength!=fileSize)throw new EprjException("TRAILING_DATA","Data after footer");
                        if(!MessageDigest.isEqual(digest.digest(),((Footer)frame.payload()).prefixSha256().array()))throw new EprjException("FOOTER_SHA","Journal prefix digest mismatch");
                    }
                    validator.accept(frame,offset,frameHeader.encodedLength,frameHeader.rawType,frameHeader.crc);
                    acceptedFrames=validator.frameCount();acceptedEvents=validator.eventCount();lastCheckpoint=validator.lastGoodCheckpoint();
                    acceptedLease=lease;
                }catch(IOException|RuntimeException failure){lease.close();throw failure;}
            }catch(EprjException ex){
                if(hardLimit(ex))throw ex;errorCode=ex.code();reason=ex.getMessage();return;
            }
            try(acceptedLease){
                scanVisitor.visit(acceptedFrames-1,validator.frames().get(acceptedFrames-1),frame);
                offset+=frameHeader.encodedLength;validEnd=offset;
                if(frame.type()==FrameType.FOOTER){status=Status.READY;errorCode="";reason="Verified complete journal";return;}
                updateDigest(digest,offset-frameHeader.encodedLength,frameHeader.encodedLength);
            }
        }
    }
    private static boolean hardLimit(EprjException exception){return Set.of("FRAME_COUNT","MEMORY_LIMIT","FILE_LIMIT","DECODE_LIMIT","COMPRESSION_RATIO","CANCELLED").contains(exception.code());}
    private record FrameHeader(int stored,int decoded,int rawType,int encodedLength,int crc){}
    private FrameHeader parseHeader(byte[] fixed,long offset)throws EprjException{
        ByteBuffer h=ByteBuffer.wrap(fixed).order(ByteOrder.LITTLE_ENDIAN);
        long stored=Integer.toUnsignedLong(h.getInt()),decoded=Integer.toUnsignedLong(h.getInt());int type=h.getShort()&65535;
        h.get();int flags=h.get()&255;long sequence=h.getLong(),base=h.getLong();int crc=h.getInt();
        if(stored>MAX_FRAME_BYTES||decoded>MAX_FRAME_BYTES)throw new EprjException("FRAME_LIMIT","Stored/decoded frame cap before allocation");
        if((flags&~1)!=0||sequence<0||base<0)throw new EprjException("FRAME_HEADER","Invalid frame fields");
        long length=FRAME_HEADER_BYTES+stored;
        if(length>fileSize-offset)throw new EprjException("TRUNCATED_FRAME","Partial frame payload");
        return new FrameHeader((int)stored,(int)decoded,type,(int)length,crc);
    }
    private FrameLease readRaw(long offset,byte[] fixed,FrameHeader frameHeader)throws IOException{
        ByteBudget.Account account=budget.account();
        try{
            account.grow(frameHeader.encodedLength);byte[] raw=new byte[frameHeader.encodedLength];System.arraycopy(fixed,0,raw,0,FRAME_HEADER_BYTES);
            if(frameHeader.stored>0)readExactly(offset+FRAME_HEADER_BYTES,raw,FRAME_HEADER_BYTES,frameHeader.stored);
            Frame decoded=EprjWire.decodeFrame(raw,account,scanning||chargeLeases?decodeBudget:null,cancelled);return new FrameLease(decoded,account);
        }catch(IOException|RuntimeException ex){account.close();if(ex instanceof IOException io)throw io;throw new EprjException("INVALID_DATA","Invalid typed frame",ex);}
    }
    public synchronized FrameLease leaseFrame(int ordinal)throws IOException{
        ensureOpen();if(ordinal<0||ordinal>=acceptedFrames)throw new EprjException("OFFSET","Frame ordinal outside verified prefix");
        if(channel.size()!=fileSize)throw new EprjException("FILE_CHANGED","Journal size changed after verification");
        var expected=validator.frames().get(ordinal);byte[] fixed=new byte[FRAME_HEADER_BYTES];readExactly(expected.offset(),fixed);
        FrameHeader actual=parseHeader(fixed,expected.offset());
        if(actual.encodedLength!=expected.encodedLength()||actual.rawType!=expected.rawType()||actual.crc!=expected.crc32c())throw new EprjException("FILE_CHANGED","Verified frame header changed");
        FrameLease lease=readRaw(expected.offset(),fixed,actual);
        if(lease.frame().sequence()!=ordinal){lease.close();throw new EprjException("FILE_CHANGED","Verified frame sequence changed");}return lease;
    }
    /** Transient inspection convenience. Retained consumers must use leaseFrame instead. */
    public Frame readFrame(int ordinal)throws IOException{try(var lease=leaseFrame(ordinal)){return lease.frame();}}
    public synchronized Frame readAt(long verifiedOffset)throws IOException{
        ensureOpen();int ordinal=validator.frames().findOffset(verifiedOffset);if(ordinal<0)throw new EprjException("OFFSET","Offset is not a verified frame boundary");return readFrame(ordinal);
    }
    public void visitFrames(FrameVisitor visitor)throws IOException{
        for(int i=0;i<acceptedFrames;i++)try(var lease=leaseFrame(i)){visitor.visit(i,frames().get(i),lease.frame());}
    }
    public synchronized PageLease leasePage(long pageId)throws IOException{
        ensureOpen();PageEntry existing=pageCache.get(pageId);if(existing!=null)return new PageLease(existing);
        int[] locator=validator.pageLocator(pageId);if(locator[0]>=acceptedFrames)throw new EprjException("REFERENCES","Page is outside verified prefix");
        try(var frame=leaseFrame(locator[0])){
            if(!(frame.frame().payload() instanceof SectionPages list)||locator[1]>=list.pages().size())throw new EprjException("REFERENCES","Invalid page locator");
            SectionPage page=list.pages().get(locator[1]);if(page.pageId()!=pageId)throw new EprjException("REFERENCES","Page locator id mismatch");
            long bytes=pageBytes(page);
            if(bytes>limits.decodedCacheBytes())throw new EprjException("MEMORY_LIMIT","Single page exceeds decoded cache policy");
            Iterator<Map.Entry<Long,PageEntry>> entries=pageCache.entrySet().iterator();
            while(cachedPageBytes>limits.decodedCacheBytes()-bytes&&entries.hasNext()){
                var entry=entries.next();if(entry.getValue().pins==0){entries.remove();cachedPageBytes-=entry.getValue().bytes;entry.getValue().reservation.close();}
            }
            if(cachedPageBytes>limits.decodedCacheBytes()-bytes)throw new EprjException("MEMORY_LIMIT","Pinned pages exhaust decoded cache");
            var reservation=budget.reserve(bytes);PageEntry admitted=new PageEntry(page,bytes,reservation);pageCache.put(pageId,admitted);cachedPageBytes+=bytes;return new PageLease(admitted);
        }
    }
    private void evict(long id,PageEntry entry){if(pageCache.remove(id,entry)){cachedPageBytes-=entry.bytes;entry.reservation.close();}}
    /** One session per candidate/current scene. Keep it alive through the scene's final consumer. */
    public final class ReaderSession implements SeekEngine.Source,AutoCloseable {
        private final Map<Long,PageLease> pinned=new HashMap<>();
        private final ByteBudget.Reservation assembly;
        private boolean released;
        private boolean cursorOpened;
        private ReaderSession()throws EprjException{
            // Includes COW cells+one transient clone, bounded track history and channel/boundary/gap tables.
            assembly=budget.reserve(16L*1024*1024);
        }
        public SceneMaterializer.PageResolver pages(){return id->{
            synchronized(this){if(released)throw new IllegalStateException("Scene session is closed");
                try{return pinned.computeIfAbsent(id,key->{try{return leasePage(key);}catch(IOException ex){throw new UncheckedIOException(ex);}}).page();}
                catch(UncheckedIOException ex){throw ex;}}
        };}
        public Checkpoint readCheckpoint(CheckpointIndex location)throws IOException{
            Frame frame=readAt(location.frameOffset());if(!(frame.payload() instanceof Checkpoint checkpoint))throw new EprjException("OFFSET","Checkpoint locator points to another type");return checkpoint;
        }
        public SeekEngine.EventCursor eventsAfter(CheckpointIndex checkpoint)throws IOException{
            ensureOpen();synchronized(this){if(released||cursorOpened)throw new EprjException("SCENE_SESSION","Use a separate session for each seek candidate");cursorOpened=true;}
            int found=checkpoint==null?-1:validator.frames().findOffset(checkpoint.frameOffset());
            if(checkpoint!=null&&found<0)throw new EprjException("OFFSET","Unverified checkpoint offset");int initial=found+1;
            return new SeekEngine.EventCursor(){
                int ordinal=initial,eventIndex;FrameLease frame;List<TimedEvent> events=List.of();boolean done;
                public boolean hasNext()throws IOException{
                    if(done)return false;
                    while(eventIndex>=events.size()){
                        if(frame!=null){frame.close();frame=null;}events=List.of();eventIndex=0;
                        if(ordinal>=acceptedFrames)return false;
                        frame=leaseFrame(ordinal++);if(frame.frame().payload() instanceof EventBatch batch)events=batch.events();
                    }
                    return true;
                }
                public TimedEvent next()throws IOException{if(!hasNext())throw new EOFException();return events.get(eventIndex++);}
                public void close(){done=true;if(frame!=null){frame.close();frame=null;}events=List.of();}
            };
        }
        public synchronized void close(){if(released)return;released=true;for(PageLease lease:pinned.values())lease.close();pinned.clear();assembly.close();}
    }
    public synchronized ReaderSession openSession()throws IOException{ensureOpen();if(status!=Status.READY)throw new EprjException("NOT_READY","Recover prefix explicitly before playback");return new ReaderSession();}
    /** Explicit managed recovered-copy path; the ordinary READY admission rule remains unchanged. */
    public synchronized void authorizeRecoveredPrefix(RecoveredPrefix proof,BooleanSupplier cancelled)throws IOException{
        ensureOpen();Objects.requireNonNull(proof);Objects.requireNonNull(cancelled);
        if(status!=Status.RECOVERABLE||validEnd!=fileSize||!errorCode.equals("NO_FOOTER")
            ||fileSize!=proof.bytes()||!header.recordingId().equals(proof.recordingId()))
            throw new EprjException("RECOVERED_PROOF","Recovered copy identity/prefix does not match admission");
        try(var charge=budget.reserve(65536)){
            MessageDigest digest=sha256();byte[] scratch=new byte[65536];long offset=0;
            while(offset<fileSize){
                if(cancelled.getAsBoolean()||Thread.currentThread().isInterrupted())throw new InterruptedIOException("Recovered verification cancelled");
                int count=(int)Math.min(scratch.length,fileSize-offset);readExactly(offset,scratch,0,count);digest.update(scratch,0,count);offset+=count;
            }
            if(!HexFormat.of().formatHex(digest.digest()).equals(proof.sha256()))throw new EprjException("RECOVERED_PROOF","Recovered copy digest mismatch");
            recoveredAuthorized=true;
        }
    }
    public synchronized ReaderSession openRecoveredSession()throws IOException{
        ensureOpen();if(!recoveredAuthorized)throw new EprjException("RECOVERED_PROOF","Explicit recovered-copy verification is required");return new ReaderSession();
    }
    public ReaderSession seekSource()throws IOException{return openSession();}
    public synchronized CheckpointSeekIndex seekIndex()throws IOException{
        ensureOpen();if(derivedSeekIndex!=null)return derivedSeekIndex;
        seekIndexReservation=budget.reserve(checkpointLocators().size()*32L);
        try{derivedSeekIndex=new CheckpointSeekIndex(checkpointLocators(),fileSize);return derivedSeekIndex;}
        catch(RuntimeException ex){seekIndexReservation.close();seekIndexReservation=null;throw new EprjException("INDEX","Invalid derived seek index",ex);}
    }
    private void updateDigest(MessageDigest digest,long offset,int length)throws IOException{
        byte[] scratch=new byte[Math.min(8192,length)];int consumed=0;
        while(consumed<length){int count=Math.min(scratch.length,length-consumed);readExactly(offset+consumed,scratch,0,count);digest.update(scratch,0,count);consumed+=count;}
    }
    private void readExactly(long offset,byte[] bytes)throws IOException{readExactly(offset,bytes,0,bytes.length);}
    private void readExactly(long offset,byte[] bytes,int start,int length)throws IOException{
        ByteBuffer destination=ByteBuffer.wrap(bytes,start,length);long at=offset;
        while(destination.hasRemaining()){checkCancelled();int count=channel.read(destination,at);if(count<0)throw new EprjException("TRUNCATED_FRAME","Unexpected EOF");if(count==0)throw new EprjException("IO_STALL","Regular file read made no progress");at+=count;}
    }
    private void checkCancelled()throws EprjException{if(cancelled.getAsBoolean()||Thread.currentThread().isInterrupted())throw new EprjException("CANCELLED","Replay decode cancelled");}
    private static long pageBytes(SectionPage p){
        long bytes=384+p.palette().size()*16L+p.packed().size()+p.knownMask().size()+p.blockLight().size()+p.skyLight().size()+p.digest().size();
        if(p.biome()!=null){bytes+=128+p.biome().packed().size();for(String s:p.biome().palette())bytes+=64+s.length()*2L;}
        for(var a:p.attachments())bytes+=384+a.adapterKey().length()*2L+(a.data() instanceof OpaqueVisual data?data.bytes().size():256);return bytes;
    }
    private static MessageDigest sha256()throws EprjException{try{return MessageDigest.getInstance("SHA-256");}catch(NoSuchAlgorithmException ex){throw new EprjException("SHA256","SHA256 unavailable",ex);}}
    private void ensureOpen()throws EprjException{if(closed)throw new EprjException("CLOSED","Reader is closed");}
    private void ensureOpenUnchecked(){if(closed)throw new IllegalStateException("Reader is closed");}
    @Override public synchronized void close()throws IOException{
        if(closed)return;closed=true;
        Throwable failure=null;
        try{
            var iterator=pageCache.entrySet().iterator();while(iterator.hasNext()){PageEntry entry=iterator.next().getValue();if(entry.pins==0){iterator.remove();cachedPageBytes-=entry.bytes;entry.reservation.close();}}
            if(derivedSeekIndex!=null)derivedSeekIndex.close();if(seekIndexReservation!=null)seekIndexReservation.close();
            validator.close();
        }catch(RuntimeException cleanup){failure=cleanup;}
        try{closePhysicalChannel();}catch(IOException|RuntimeException cleanup){if(failure==null)failure=cleanup;else failure.addSuppressed(cleanup);}
        if(failure instanceof IOException io)throw io;if(failure instanceof RuntimeException runtime)throw runtime;
    }
    public synchronized boolean physicalCloseConfirmed(){return physicalCloseConfirmed;}
    private void closePhysicalChannel()throws IOException{
        if(closeReported)return;
        IOException failure=null;
        try{if(channel!=null)channel.close();physicalCloseConfirmed=true;}
        catch(IOException io){failure=io;}
        catch(RuntimeException unchecked){failure=new IOException("READER_PHYSICAL_CLOSE_FAILED",unchecked);}
        finally{closeReported=true;}
        try{closeObserver.closed(physicalCloseConfirmed,failure);}
        catch(RuntimeException callback){if(failure==null)failure=new IOException("READER_CLOSE_OBSERVER_FAILED",callback);else failure.addSuppressed(callback);}
        if(failure!=null)throw failure;
    }
}
