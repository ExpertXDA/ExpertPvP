package dev.expertpvp.replay.storage.transport;

import dev.expertpvp.modules.MatchManifest;
import dev.expertpvp.replay.model.EprjModel.Bytes;
import dev.expertpvp.replay.storage.*;
import java.io.IOException;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.Path;
import java.util.*;

/** Immutable worker-side transport contracts. Paths are trusted outer-service selections, never bundle instructions. */
public final class TransportModel {
    public static final int MAX_JOURNALS=256,MAX_SOURCES=256,MAX_ENTRIES=769;
    public static final long GROUPING_LIMIT=1024L*1024,SUMMARY_LIMIT=32L*1024*1024,NOTES_LIMIT=1024L*1024;
    private TransportModel(){}
    public enum Kind {
        GROUPING(1),JOURNAL(2),RAW_SUMMARY(3),RAW_NOTES(4);
        private final int id;Kind(int id){this.id=id;}public int id(){return id;}
        public static Kind of(int id)throws EprjException{for(var value:values())if(value.id==id)return value;throw new EprjException("BUNDLE_KIND","Unknown bundle entry kind");}
    }
    public enum Privacy {ORIGINAL,HIDE_NAMES_HOST_TEXT}
    public enum JournalMode {COMPLETE,RECOVERED_PREFIX}
    public enum Format {EPRJ,EPRB1}
    @FunctionalInterface public interface Cancellation {
        Cancellation NONE=()->false;
        boolean cancelled();
        default void check()throws EprjException{if(cancelled())throw new EprjException("CANCELLED","Transport operation cancelled");}
        /** Per auxiliary read handle, after physical close. A false receipt must retain outer guards/permits. */
        default void readClosed(Path path,boolean physicalCloseConfirmed,IOException failure){}
    }
    @FunctionalInterface public interface IoAction {void run()throws IOException;}
    public record TransportLimits(EprjLimits journalLimits,long maxOperationBytes){
        public static final TransportLimits DEFAULT=new TransportLimits(EprjLimits.DEFAULT,2L*1024*1024*1024+64L*1024*1024);
        public TransportLimits{Objects.requireNonNull(journalLimits);if(maxOperationBytes<72)throw new IllegalArgumentException("Invalid transport byte admission");}
    }
    public record Grouping(MatchManifest manifest,Privacy privacy){public Grouping{Objects.requireNonNull(manifest);Objects.requireNonNull(privacy);}}
    public record PrefixIdentity(UUID recordingId,long bytes,Bytes sha256){
        public PrefixIdentity{Objects.requireNonNull(recordingId);Objects.requireNonNull(sha256);if(bytes<64||sha256.size()!=32)throw new IllegalArgumentException("Invalid recovered-prefix identity");}
    }
    public record JournalSource(Path path,JournalMode mode,PrefixIdentity expectedPrefix){
        public JournalSource(Path path,JournalMode mode){this(path,mode,null);}
        public JournalSource{Objects.requireNonNull(path);Objects.requireNonNull(mode);if(mode==JournalMode.RECOVERED_PREFIX&&expectedPrefix==null)throw new IllegalArgumentException("Explicit recovered-prefix identity required");}
    }
    public record CompanionSource(Kind kind,UUID sourceMatchId,Path path){
        public CompanionSource{Objects.requireNonNull(kind);Objects.requireNonNull(sourceMatchId);Objects.requireNonNull(path);if(kind!=Kind.RAW_SUMMARY&&kind!=Kind.RAW_NOTES)throw new IllegalArgumentException("Not a companion kind");}
    }
    public record BundleSource(Grouping grouping,List<JournalSource> journals,List<CompanionSource> companions){
        public BundleSource{Objects.requireNonNull(grouping);journals=List.copyOf(journals);companions=List.copyOf(companions);if(journals.size()>MAX_JOURNALS||companions.size()>MAX_SOURCES*2)throw new IllegalArgumentException("Bundle entry admission");}
    }
    /** Root owns this CREATE_NEW leaf and keeps its native guard through write, verification and close receipt. */
    public record OutputTarget(Path path,SeekableByteChannel channel,IoAction force){
        public OutputTarget{Objects.requireNonNull(path);Objects.requireNonNull(channel);Objects.requireNonNull(force);}
    }
    @FunctionalInterface public interface OutputFactory {OutputTarget create(Path fixedGeneratedPath)throws IOException;}
    public record JournalInfo(UUID recordingId,long bytes,Bytes sha256,JournalMode mode,int frames,long events,
                              Set<UUID> sourceMatchIds,boolean unknownOptionalFrames){
        public JournalInfo{Objects.requireNonNull(recordingId);Objects.requireNonNull(sha256);Objects.requireNonNull(mode);sourceMatchIds=Set.copyOf(sourceMatchIds);if(sourceMatchIds.size()>MAX_SOURCES)throw new IllegalArgumentException("Source match admission");}
    }
    public record Entry(Kind kind,UUID contentId,long payloadOffset,long bytes,Bytes sha256,JournalInfo journal){
        public Entry{Objects.requireNonNull(kind);Objects.requireNonNull(contentId);Objects.requireNonNull(sha256);}
    }
    public static final class MetadataLease implements AutoCloseable {
        static final MetadataLease NONE=new MetadataLease(null);private final ByteBudget.Reservation reservation;private boolean closed;
        MetadataLease(ByteBudget.Reservation reservation){this.reservation=reservation;}
        @Override public synchronized void close(){if(!closed){closed=true;if(reservation!=null)reservation.close();}}
    }
    public record Inspection(Format format,Grouping grouping,List<Entry> entries,long bytes,Bytes sha256,List<String> warnings,MetadataLease metadata) implements AutoCloseable {
        public Inspection(Format format,Grouping grouping,List<Entry> entries,long bytes,Bytes sha256,List<String> warnings){this(format,grouping,entries,bytes,sha256,warnings,MetadataLease.NONE);}
        public Inspection{Objects.requireNonNull(format);entries=List.copyOf(entries);Objects.requireNonNull(sha256);warnings=List.copyOf(warnings);Objects.requireNonNull(metadata);}
        @Override public void close(){metadata.close();}
    }
    public record ImportedJournal(UUID sourceRecordingId,UUID localRecordingId,Path path,JournalInfo info){
        public ImportedJournal{Objects.requireNonNull(sourceRecordingId);Objects.requireNonNull(localRecordingId);Objects.requireNonNull(path);Objects.requireNonNull(info);}
    }
    public record ImportedCompanion(Kind kind,UUID sourceMatchId,Path path,long bytes,Bytes sha256){
        public ImportedCompanion{Objects.requireNonNull(kind);Objects.requireNonNull(sourceMatchId);Objects.requireNonNull(path);Objects.requireNonNull(sha256);}
    }
    /** Validated operation-owned staging only. Root still owns guards, namespace publication and catalog transactions. */
    public record Imported(Grouping grouping,List<ImportedJournal> journals,List<ImportedCompanion> companions,long sourceBytes,Bytes sourceSha256,MetadataLease metadata) implements AutoCloseable {
        public Imported(Grouping grouping,List<ImportedJournal> journals,List<ImportedCompanion> companions,long sourceBytes,Bytes sourceSha256){this(grouping,journals,companions,sourceBytes,sourceSha256,MetadataLease.NONE);}
        public Imported{journals=List.copyOf(journals);companions=List.copyOf(companions);Objects.requireNonNull(sourceSha256);Objects.requireNonNull(metadata);}
        @Override public void close(){metadata.close();}
    }
    /** Verified output bytes, not a successful physical-close/catalog publication receipt. */
    public record Exported(Path path,long bytes,Bytes sha256,Privacy privacy,List<String> warnings){
        public Exported{Objects.requireNonNull(path);Objects.requireNonNull(sha256);Objects.requireNonNull(privacy);warnings=List.copyOf(warnings);}
    }
}
