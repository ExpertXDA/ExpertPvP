package dev.expertpvp.replay.storage.library;

import dev.expertpvp.modules.MatchManifest;
import dev.expertpvp.replay.storage.ByteBudget;
import dev.expertpvp.replay.storage.EprjException;
import dev.expertpvp.replay.storage.fs.*;
import dev.expertpvp.replay.storage.transport.TransportModel.*;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import static dev.expertpvp.replay.storage.library.StorageModel.*;

/** Serialized import/catalog composition. Bundle strings never select local paths or global identities. */
public final class StorageImportPublication {
    private final ReplayStorageService.BulkContext context;
    public StorageImportPublication(ReplayStorageService.BulkContext context){this.context=Objects.requireNonNull(context);}
    public static final class ExportBindings implements AutoCloseable {
        private final RevisionCatalog.Snapshot<View> view;private final List<RevisionCatalog.Snapshot<Recording>> records;
        private ExportBindings(RevisionCatalog.Snapshot<View> view,List<RevisionCatalog.Snapshot<Recording>> records){this.view=view;this.records=records;}
        public View view(){return view.value();}public List<Recording> recordings(){return records.stream().map(RevisionCatalog.Snapshot::value).toList();}
        public void close(){for(var record:records)record.close();view.close();}
    }
    public ExportBindings exportBindings(UUID id,long expectedRevision)throws Exception {
        return context.withCatalog((catalog,gate)->{
            var view=catalog.view(id);if(view==null)throw new EprjException("NOT_FOUND","Local view does not exist");var records=new ArrayList<RevisionCatalog.Snapshot<Recording>>();
            try{if(expectedRevision>0&&view.value().revision()!=expectedRevision)throw new EprjException("STALE_REVISION","View changed after preview");
                if(view.value().deleteRequested()||view.value().reason().startsWith("IMPORTING"))throw new EprjException("NOT_READY","View publication is incomplete");
                for(UUID recording:view.value().recordings()){var record=catalog.recording(recording);if(record==null)throw new EprjException("NOT_FOUND","Owned recording binding is missing");records.add(record);}
                return new ExportBindings(view,records);
            }catch(Exception failure){for(var record:records)record.close();view.close();throw failure;}
        });
    }
    public final class Plan implements AutoCloseable {
        private final UUID viewId;private final UUID operationId;private final Map<UUID,UUID> mapping;private final List<UUID> journals;private final Grouping grouping;private final List<UUID> sources;private final List<CompanionFileRef> companions;
        private final List<ReplayStorageService.Permit> owners;private final ByteBudget.Reservation metadata;
        private Plan(UUID viewId,UUID operationId,Map<UUID,UUID> mapping,List<UUID> journals,Grouping grouping,List<UUID> sources,List<CompanionFileRef> companions,List<ReplayStorageService.Permit> owners,ByteBudget.Reservation metadata){this.viewId=viewId;this.operationId=operationId;this.mapping=Map.copyOf(mapping);this.journals=List.copyOf(journals);this.grouping=grouping;this.sources=List.copyOf(sources);this.companions=List.copyOf(companions);this.owners=List.copyOf(owners);this.metadata=metadata;}
        public UUID viewId(){return viewId;}public List<UUID> allocatedJournalIds(){return journals;}public Map<UUID,UUID> sourceToLocal(){return mapping;}
        public void retainCloseUncertain(String detail){for(var owner:owners)owner.retainCloseUncertain(detail);}
        @Override public void close(){metadata.close();}
    }
    public Plan begin(Inspection input)throws Exception {
        var metadata=context.budget().reserve(8L*1024*1024);boolean transferred=false;
        try{Plan result=context.withCatalog((catalog,gate)->{
            UUID viewId=UUID.randomUUID();try(var collision=catalog.view(viewId)){if(collision!=null)throw new EprjException("IMPORT_IDENTITY","Local view UUID collision");}
            var mapping=new LinkedHashMap<UUID,UUID>();var actual=new ArrayList<UUID>();var sources=new LinkedHashSet<UUID>();var companions=new ArrayList<CompanionFileRef>();
            for(var entry:input.entries()){
                if(entry.kind()==Kind.JOURNAL){mapping.put(entry.contentId(),UUID.randomUUID());actual.add(mapping.get(entry.contentId()));sources.addAll(entry.journal().sourceMatchIds());}
                else if(entry.kind()==Kind.RAW_NOTES||entry.kind()==Kind.RAW_SUMMARY){sources.add(entry.contentId());String digest=HexFormat.of().formatHex(entry.sha256().array()),base=entry.contentId().toString();
                    if(entry.kind()==Kind.RAW_SUMMARY)companions.add(new CompanionFileRef(base+".combat.json",entry.bytes(),digest,null));
                    else{companions.add(new CompanionFileRef(base+".imported-notes.json",entry.bytes(),digest,null));companions.add(new CompanionFileRef(base+".notes.json",entry.bytes(),digest,null));}
                }
            }
            MatchManifest original=input.grouping()==null?null:input.grouping().manifest();boolean missing=false;
            if(original!=null){for(var round:original.rounds())sources.add(round.sourceMatchId());for(var segment:original.segments()){sources.add(segment.sourceMatchId());if(!mapping.containsKey(segment.recordingId())){mapping.put(segment.recordingId(),UUID.randomUUID());missing=true;}}}
            if(mapping.size()>256||sources.size()>256)throw new EprjException("IMPORT_LIMIT","Local view/reference admission exceeded");
            var locals=new HashSet<UUID>();var owners=new ArrayList<ReplayStorageService.Permit>();
            for(var entry:mapping.entrySet()){
                UUID local=entry.getValue();if(mapping.containsKey(local)||!locals.add(local))throw new EprjException("IMPORT_IDENTITY","Source/local UUID collision");
                try(var collision=catalog.recording(local)){if(collision!=null)throw new EprjException("IMPORT_IDENTITY","Local recording UUID collision");}
                owners.add(context.holdWrite(gate,local));boolean present=actual.contains(local);
                catalog.write(new Recording(local,entry.getKey(),1,context.nowMillis(),present?Placement.STAGING:Placement.SAVED,Publication.INVALID,present?Operation.IMPORTING:Operation.NONE,true,false,false,0,Map.of(),present?"IMPORTING_"+context.operationId():"MISSING_IMPORTED_REFERENCE"),0);
            }
            boolean partial=missing||original==null||original.partial()||input.entries().stream().anyMatch(entry->entry.journal()!=null&&entry.journal().mode()==JournalMode.RECOVERED_PREFIX);
            var rounds=original==null?List.<MatchManifest.RoundRef>of():original.rounds();var segments=new ArrayList<MatchManifest.SegmentRef>();
            if(original!=null)for(var segment:original.segments()){UUID local=mapping.get(segment.recordingId());segments.add(new MatchManifest.SegmentRef(local,segment.sourceMatchId(),local+".eprj",segment.startUs(),segment.endUs(),segment.firstEventSeq(),segment.lastEventSeq(),segment.partial(),segment.reason()));}
            var privacy=input.grouping()==null?Privacy.ORIGINAL:input.grouping().privacy();var manifest=new MatchManifest(viewId,1,"IMPORT",rounds,segments,partial,original==null?"Imported journal; logical match outcome unknown":original.reason());
            catalog.write(new View(viewId,1,context.nowMillis(),List.copyOf(mapping.values()),List.copyOf(sources),manifest,false,true,false,false,viewId,companions,"IMPORTING_"+context.operationId()+(privacy==Privacy.HIDE_NAMES_HOST_TEXT?"_PRIVATE":"")),0);
            return new Plan(viewId,context.operationId(),mapping,actual,new Grouping(manifest,privacy),List.copyOf(sources),companions,owners,metadata);
        });transferred=true;return result;}finally{if(!transferred)metadata.close();}
    }
    public void prepare(Plan plan,Imported imported,Map<Path,FileIdentity> closedOutputs,List<CompanionFileRef> publishedCompanions,Cancellation cancel)throws Exception {
        var companions=validatedCompanions(plan,publishedCompanions);var prepared=new LinkedHashMap<UUID,Map<Role,FileRef>>();
        for(var journal:imported.journals()){
            cancel.check();if(!Objects.equals(plan.mapping.get(journal.sourceRecordingId()),journal.localRecordingId()))throw new EprjException("IMPORT_IDENTITY","Local recording mapping changed");
            var expected=closedOutputs.get(journal.path().toAbsolutePath().normalize());if(expected==null||expected.size()!=journal.info().bytes()||!expected.sha256().equals(HexFormat.of().formatHex(journal.info().sha256().array())))throw new EprjException("IMPORT_IDENTITY","Staged journal has no confirmed close identity");
            var publication=journal.info().mode()==JournalMode.RECOVERED_PREFIX?Publication.RECOVERED_PARTIAL:Publication.READY;
            String metadata="{\"schemaVersion\":1,\"recordingId\":\""+journal.localRecordingId()+"\",\"sourceRecordingId\":\""+journal.sourceRecordingId()+"\",\"status\":\""+publication+"\",\"journal\":\""+Role.JOURNAL.fileName(journal.localRecordingId())+"\",\"bytes\":"+expected.size()+",\"sha256\":\""+expected.sha256()+"\"}";
            String manifestName=Role.MANIFEST.fileName(journal.localRecordingId());FileIdentity manifest;
            try(var file=context.operationDirectory().createNew(manifestName)){ByteBuffer bytes=ByteBuffer.wrap(metadata.getBytes(StandardCharsets.UTF_8));int stalls=0;while(bytes.hasRemaining()){int written=file.channel().write(bytes);if(written==0&&++stalls>16)throw new IOException("Import manifest write stalled");if(written>0)stalls=0;}file.force();manifest=file.identity(32768,cancel::cancelled);if(!file.closeReceipt().confirmed())throw new ManagedFsException(ManagedFileAccess.Code.CLOSE_UNCERTAIN,"Import manifest close unconfirmed");}
            var refs=new EnumMap<Role,FileRef>(Role.class);refs.put(Role.JOURNAL,new FileRef(Role.JOURNAL,expected.size(),expected.sha256(),expected));refs.put(Role.MANIFEST,new FileRef(Role.MANIFEST,manifest.size(),manifest.sha256(),manifest));prepared.put(journal.localRecordingId(),refs);
        }
        context.withCatalog((catalog,gate)->{
            try(var view=catalog.view(plan.viewId)){
                if(view==null||view.value().revision()!=1||!view.value().reason().startsWith("IMPORTING_"))throw new EprjException("STALE_REVISION","Import intent changed before preparation");
                for(var entry:prepared.entrySet())try(var previous=catalog.recording(entry.getKey())){
                    if(previous==null||previous.value().revision()!=1||previous.value().operation()!=Operation.IMPORTING||!previous.value().files().isEmpty())throw new EprjException("STALE_REVISION","Import recording intent changed before preparation");
                    var old=previous.value();catalog.write(new Recording(old.id(),old.sourceRecordingId(),2,old.createdMillis(),Placement.STAGING,Publication.INVALID,Operation.IMPORTING,true,false,false,0,entry.getValue(),"IMPORTING_"+plan.operationId),1);
                }
                catalog.write(new View(view.value().id(),2,view.value().createdMillis(),view.value().recordings(),view.value().sourceMatches(),view.value().grouping(),false,true,false,false,view.value().importNamespace(),companions,view.value().reason()),1);
            }return null;
        });
    }
    private static List<CompanionFileRef> validatedCompanions(Plan plan,List<CompanionFileRef> published)throws EprjException {
        var byLeaf=new HashMap<String,CompanionFileRef>();for(var file:published)if(byLeaf.put(file.leaf(),file)!=null)throw new EprjException("IMPORT_IDENTITY","Duplicate published companion leaf");
        var result=new ArrayList<CompanionFileRef>();for(var expected:plan.companions){var actual=byLeaf.remove(expected.leaf());if(actual==null||actual.identity()==null||actual.bytes()!=expected.bytes()||!actual.sha256().equals(expected.sha256()))throw new EprjException("IMPORT_IDENTITY","Published companion differs from its durable intent");result.add(actual);}
        if(!byLeaf.isEmpty())throw new EprjException("IMPORT_IDENTITY","Unexpected published companion leaf");return List.copyOf(result);
    }
    public void commit(Plan plan,Imported imported,Map<Path,FileIdentity> closedOutputs,Cancellation cancel)throws Exception {
        try{context.withCatalog((catalog,gate)->{
            try(var view=catalog.view(plan.viewId);var destination=context.files().pin(context.root().resolve("saved"),true)){
                var held=new ArrayList<ManagedFileAccess.GuardedFile>();Throwable primary=null;
                try{
                if(view==null||view.value().revision()!=2||!view.value().reason().startsWith("IMPORTING_")||view.value().companions().stream().anyMatch(file->file.identity()==null))throw new EprjException("STALE_REVISION","Prepared import intent changed before publication");
                for(var journal:imported.journals()){
                    cancel.check();if(!Objects.equals(plan.mapping.get(journal.sourceRecordingId()),journal.localRecordingId()))throw new EprjException("IMPORT_IDENTITY","Local recording mapping changed");
                    RevisionCatalog.Snapshot<Recording> previous=catalog.recording(journal.localRecordingId());if(previous==null)throw new EprjException("STALE_REVISION","Prepared import recording is missing");
                    Recording old;try(previous){old=previous.value();if(old.revision()!=2||old.operation()!=Operation.IMPORTING)throw new EprjException("STALE_REVISION","Prepared import recording changed");}
                    var expected=old.files().get(Role.JOURNAL);var expectedManifest=old.files().get(Role.MANIFEST);if(expected==null||expectedManifest==null)throw new EprjException("IMPORT_IDENTITY","Prepared import file ownership is incomplete");
                    var moved=context.operationDirectory().move(journal.path().getFileName().toString(),destination,Role.JOURNAL.fileName(journal.localRecordingId()),expected.identity(),null);if(!moved.confirmed())throw new ManagedFsException(moved.code(),"Imported journal move unconfirmed");
                    var heldJournal=destination.openRead(Role.JOURNAL.fileName(journal.localRecordingId()));held.add(heldJournal);if(!moved.identity().matches(heldJournal.identity(moved.identity().size(),cancel::cancelled)))throw new EprjException("IMPORT_IDENTITY","Saved journal changed before catalog publication");
                    var publication=journal.info().mode()==JournalMode.RECOVERED_PREFIX?Publication.RECOVERED_PARTIAL:Publication.READY;
                    String manifestName=Role.MANIFEST.fileName(journal.localRecordingId());var manifest=context.operationDirectory().move(manifestName,destination,manifestName,expectedManifest.identity(),null);if(!manifest.confirmed())throw new ManagedFsException(manifest.code(),"Import manifest publication unconfirmed");
                    var heldManifest=destination.openRead(manifestName);held.add(heldManifest);if(!manifest.identity().matches(heldManifest.identity(manifest.identity().size(),cancel::cancelled)))throw new EprjException("IMPORT_IDENTITY","Saved manifest changed before catalog publication");
                    var refs=new EnumMap<Role,FileRef>(Role.class);refs.put(Role.JOURNAL,new FileRef(Role.JOURNAL,moved.identity().size(),moved.identity().sha256(),moved.identity()));refs.put(Role.MANIFEST,new FileRef(Role.MANIFEST,manifest.identity().size(),manifest.identity().sha256(),manifest.identity()));
                    catalog.write(new Recording(old.id(),old.sourceRecordingId(),3,old.createdMillis(),Placement.SAVED,publication,Operation.NONE,true,false,false,0,refs,"IMPORTED_SAVED"),2);
                }
                for(var entry:closedOutputs.entrySet()){String leaf=entry.getKey().getFileName().toString();if(context.operationDirectory().absent(leaf))continue;var receipt=context.operationDirectory().delete(leaf,entry.getValue(),entry.getValue().size(),cancel::cancelled);if(!receipt.deleted())throw new ManagedFsException(receipt.code(),"Import staging cleanup unconfirmed");}
                cancel.check();var m=plan.grouping.manifest();var grouping=new MatchManifest(m.viewId(),3,m.operation(),m.rounds(),m.segments(),m.partial(),m.reason());
                catalog.write(new View(plan.viewId,3,view.value().createdMillis(),List.copyOf(plan.mapping.values()),plan.sources,grouping,false,true,false,false,plan.viewId,view.value().companions(),"IMPORTED_SAVED"+(plan.grouping.privacy()==Privacy.HIDE_NAMES_HOST_TEXT?"_PRIVATE":"")),2);
                }catch(Exception failure){primary=failure;throw failure;}finally{boolean confirmed=true;for(var file:held)confirmed&=file.closeReceipt().confirmed();if(!confirmed){var close=new ManagedFsException(ManagedFileAccess.Code.CLOSE_UNCERTAIN,"Saved import leaf close unconfirmed");if(primary!=null)primary.addSuppressed(close);else throw close;}}
                if(!destination.closeReceipt().confirmed())throw new ManagedFsException(ManagedFileAccess.Code.CLOSE_UNCERTAIN,"Saved import directory close unconfirmed");return null;
            }
        });}catch(Exception failure){if(uncertain(failure))plan.retainCloseUncertain("Imported native publication close unconfirmed");throw failure;}
    }
    private static boolean uncertain(Throwable failure){if(failure instanceof ManagedFsException nativeFailure&&(nativeFailure.code()==ManagedFileAccess.Code.CLOSE_UNCERTAIN||nativeFailure.code()==ManagedFileAccess.Code.BUSY))return true;for(var suppressed:failure.getSuppressed())if(uncertain(suppressed))return true;return failure.getCause()!=null&&uncertain(failure.getCause());}
}
