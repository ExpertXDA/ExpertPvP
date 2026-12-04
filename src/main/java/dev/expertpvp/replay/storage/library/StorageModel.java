package dev.expertpvp.replay.storage.library;

import dev.expertpvp.modules.MatchManifest;
import dev.expertpvp.replay.storage.fs.FileIdentity;
import dev.expertpvp.replay.storage.fs.ManagedFileAccess;
import java.util.*;

/** Closed local ownership metadata. Imported journals never supply managed paths. */
public final class StorageModel {
    private StorageModel() { }
    public enum Placement { TEMP, SAVED, STAGING }
    public enum Publication { WRITING, READY, RECOVERY_CANDIDATE, RECOVERED_PARTIAL, INVALID }
    public enum Operation { NONE, SAVE_PENDING_MOVE, CLEANUP_PENDING, CLOSE_UNCERTAIN, IMPORTING, RECOVERING }
    public enum Role {
        JOURNAL(".eprj"), PART(".eprj.part"), INDEX(".idx"), INDEX_PART(".idx.part"), MANIFEST(".json");
        private final String suffix;
        Role(String suffix) { this.suffix=suffix; }
        public String fileName(UUID id) { return id+suffix; }
    }
    public enum Code { OK, SAVED, PROTECTED_PENDING_MOVE, DELETE_PENDING, DELETED, BUSY, QUOTA_REACHED,
        IO_FAILED, UNSAFE_PATH, STALE_REVISION, UNSUPPORTED, NOT_FOUND, CANCELLED, CLOSE_UNCERTAIN }
    public enum DeleteOrigin { REVIEW_DISMISSED, USER, KEEP_TEMP }
    /** Actual opened identity, never a filename instruction. */
    public record FileRef(Role role,long bytes,String sha256,FileIdentity identity) {
        public FileRef {
            Objects.requireNonNull(role);
            if(bytes<0||!digest(sha256)||identity==null||identity.size()!=bytes||!identity.sha256().equals(sha256))
                throw new IllegalArgumentException("Invalid owned file reference");
        }
    }
    /** Exact generated leaf ownership for an imported companion; identity is absent only while publication is pending. */
    public record CompanionFileRef(String leaf,long bytes,String sha256,FileIdentity identity) {
        public CompanionFileRef {
            leaf=ManagedFileAccess.validateLeaf(leaf);
            if(leaf.length()<42)throw new IllegalArgumentException("Invalid imported companion leaf");String source=leaf.substring(0,36),suffix=leaf.substring(36);
            try{if(!UUID.fromString(source).toString().equals(source)||!Set.of(".combat.json",".imported-notes.json",".notes.json").contains(suffix))throw new IllegalArgumentException("Invalid imported companion leaf");}catch(IllegalArgumentException invalid){throw new IllegalArgumentException("Invalid imported companion leaf",invalid);}
            if(bytes<0||!digest(sha256)||identity!=null&&(identity.size()!=bytes||!identity.sha256().equals(sha256)))
                throw new IllegalArgumentException("Invalid imported companion reference");
        }
        public boolean matchesOwnedObject(FileIdentity actual) {
            return actual!=null&&actual.size()==bytes&&actual.sha256().equals(sha256)
                &&(identity==null||identity.sameObject(actual));
        }
        public CompanionFileRef bind(FileIdentity actual) {
            if(actual==null||actual.size()!=bytes||!actual.sha256().equals(sha256))throw new IllegalArgumentException("Imported companion identity mismatch");
            return new CompanionFileRef(leaf,bytes,sha256,actual);
        }
    }
    public record Recording(UUID id,UUID sourceRecordingId,long revision,long createdMillis,Placement placement,
                            Publication publication,Operation operation,boolean saved,boolean pinned,
                            boolean deleteRequested,long reservedBytes,Map<Role,FileRef> files,String reason) {
        public Recording {
            Objects.requireNonNull(id);Objects.requireNonNull(sourceRecordingId);Objects.requireNonNull(placement);
            Objects.requireNonNull(publication);Objects.requireNonNull(operation);
            if(revision<1||createdMillis<0||reservedBytes<0)throw new IllegalArgumentException("Invalid catalog revision/size");
            files=Map.copyOf(files);if(files.size()>Role.values().length)throw new IllegalArgumentException("File role cap");
            files.forEach((role,ref)->{if(role!=ref.role())throw new IllegalArgumentException("File role mismatch");});
            text(reason,1024);
            if(placement==Placement.SAVED&&!saved)throw new IllegalArgumentException("Saved placement needs durable protection");
            if(operation==Operation.SAVE_PENDING_MOVE&&!saved)throw new IllegalArgumentException("Save pending without protection");
        }
        public long fileBytes() { long total=0;for(var file:files.values())total=Math.addExact(total,file.bytes());return total; }
        public boolean automaticDeletionExcluded() {
            return saved||pinned||publication!=Publication.READY||operation==Operation.IMPORTING
                ||operation==Operation.RECOVERING||operation==Operation.CLOSE_UNCERTAIN||placement!=Placement.TEMP;
        }
        public Recording next(Placement location,Publication state,Operation pending,boolean protect,boolean pin,
                              boolean deletion,long reserved,Map<Role,FileRef> owned,String detail) {
            return new Recording(id,sourceRecordingId,Math.addExact(revision,1),createdMillis,location,state,pending,
                protect,pin,deletion,reserved,owned,detail);
        }
    }
    /** Imported view identity deliberately differs from source match identity. */
    public record View(UUID id,long revision,long createdMillis,List<UUID> recordings,List<UUID> sourceMatches,
                       MatchManifest grouping,boolean reviewed,boolean saved,boolean pinned,boolean deleteRequested,
                       UUID importNamespace,List<CompanionFileRef> companions,String reason) {
        public View(UUID id,long revision,long createdMillis,List<UUID> recordings,List<UUID> sourceMatches,
                    MatchManifest grouping,boolean reviewed,boolean saved,boolean pinned,boolean deleteRequested,
                    UUID importNamespace,String reason) {
            this(id,revision,createdMillis,recordings,sourceMatches,grouping,reviewed,saved,pinned,deleteRequested,importNamespace,List.of(),reason);
        }
        public View {
            Objects.requireNonNull(id);
            if(revision<1||createdMillis<0)throw new IllegalArgumentException("Invalid view revision");
            recordings=unique(recordings,256);sourceMatches=unique(sourceMatches,256);companions=List.copyOf(companions);text(reason,1024);
            if(companions.size()>768||companions.stream().map(CompanionFileRef::leaf).distinct().count()!=companions.size())throw new IllegalArgumentException("Imported companion count/duplicates");
            if(!companions.isEmpty()&&(importNamespace==null||!importNamespace.equals(id)))throw new IllegalArgumentException("Companions require their view namespace");
            if(grouping!=null&&!grouping.viewId().equals(id))throw new IllegalArgumentException("Grouping local view mismatch");
            if(grouping!=null&&!new HashSet<>(recordings).containsAll(grouping.segments().stream().map(MatchManifest.SegmentRef::recordingId).toList()))
                throw new IllegalArgumentException("Missing physical recording binding");
            if(grouping!=null){
                var sources=new HashSet<>(sourceMatches);
                if(grouping.rounds().stream().anyMatch(round->!sources.contains(round.sourceMatchId()))
                    ||grouping.segments().stream().anyMatch(segment->!sources.contains(segment.sourceMatchId())))
                    throw new IllegalArgumentException("Missing source match binding");
            }
        }
        public View next(boolean wasReviewed,boolean protect,boolean pin,boolean deletion,String detail) {
            return new View(id,Math.addExact(revision,1),createdMillis,recordings,sourceMatches,grouping,
                wasReviewed,protect,pin,deletion,importNamespace,companions,detail);
        }
        public View withCompanions(List<CompanionFileRef> owned,String detail) {
            return new View(id,Math.addExact(revision,1),createdMillis,recordings,sourceMatches,grouping,
                reviewed,saved,pinned,deleteRequested,importNamespace,owned,detail);
        }
        public View retired(String detail) {
            return new View(id,Math.addExact(revision,1),createdMillis,recordings,sourceMatches,grouping,
                reviewed,saved,pinned,true,null,List.of(),detail);
        }
        public boolean automaticallyProtected() { return saved||pinned; }
    }
    public record Page<T>(List<T> entries,UUID after,boolean hasMore) {
        public Page { entries=List.copyOf(entries);if(entries.size()>64)throw new IllegalArgumentException("Page cap64"); }
    }
    public record ViewSummary(UUID id,long revision,long createdMillis,int recordings,int sources,int rounds,
                              boolean partial,boolean saved,boolean pinned,boolean deleteRequested,boolean imported) { }
    public record Result(Code code,String message,UUID viewId,long revision) {
        public Result { Objects.requireNonNull(code);text(message,1024);if(revision<0)throw new IllegalArgumentException("revision"); }
        public boolean completed() { return code==Code.OK||code==Code.SAVED||code==Code.DELETED; }
    }
    static boolean digest(String value) { return value!=null&&value.matches("[0-9a-f]{64}"); }
    static void text(String value,int cap) { if(value==null||value.length()>cap||value.chars().anyMatch(c->c==0))throw new IllegalArgumentException("Invalid metadata text"); }
    private static List<UUID> unique(List<UUID> list,int cap) {
        list=List.copyOf(list);if(list.size()>cap||new HashSet<>(list).size()!=list.size())throw new IllegalArgumentException("Reference count/duplicates");return list;
    }
}
