package dev.expertpvp.replay.storage.transport;

import dev.expertpvp.replay.model.EprjModel.Bytes;
import dev.expertpvp.replay.storage.*;
import java.io.*;
import java.nio.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.util.*;
import java.util.function.Supplier;
import static dev.expertpvp.replay.storage.transport.TransportModel.*;
import static dev.expertpvp.replay.storage.transport.TransportIo.*;

/** Synchronous storage-worker helper. Root owns native guards, leases, scheduling and publication. */
public final class ReplayTransport {
    private static final long METADATA_BYTES=12L*1024*1024+SCRATCH;
    private final TransportLimits limits;private final ByteBudget budget;private final EprjDecodeBudget decodeBudget;
    public ReplayTransport(TransportLimits limits,ByteBudget budget){this.limits=Objects.requireNonNull(limits);this.budget=Objects.requireNonNull(budget);decodeBudget=EprjDecodeBudget.forOperation(limits.maxOperationBytes());if(budget.limit()>limits.journalLimits().managedBytes())throw new IllegalArgumentException("Shared transport budget exceeds policy");}
    EprjDecodeBudget decodeBudget(){return decodeBudget;}
    public Inspection inspect(Path ownedSnapshot,Cancellation cancel)throws IOException{
        Objects.requireNonNull(cancel);var memory=budget.reserve(METADATA_BYTES);boolean transferred=false;
        try{cancel.check();var data=BundleInspector.inspect(file(ownedSnapshot),limits,budget,decodeBudget,new byte[SCRATCH],cancel).inspection();var result=new Inspection(data.format(),data.grouping(),data.entries(),data.bytes(),data.sha256(),data.warnings(),new MetadataLease(memory));transferred=true;return result;}
        finally{if(!transferred)memory.close();}
    }
    /** Internal/test compatibility. Production supplies native guarded output creation through the overload. */
    public Imported stageImport(Path ownedSnapshot,Path emptyManagedStaging,Supplier<UUID> recordingIds,Cancellation cancel)throws IOException{
        var outputs=new NioOutputs();Imported result=null;try{Path staging=emptyDirectory(emptyManagedStaging);result=stageImport(ownedSnapshot,staging,recordingIds,outputs,cancel);outputs.close();return result;}catch(IOException|RuntimeException failure){if(result!=null)result.close();try{outputs.close();}catch(IOException cleanup){failure.addSuppressed(cleanup);}throw failure;}
    }
    public Imported stageImport(Path ownedSnapshot,Path emptyManagedStaging,Supplier<UUID> recordingIds,OutputFactory outputs,Cancellation cancel)throws IOException{
        Objects.requireNonNull(recordingIds);Objects.requireNonNull(outputs);Objects.requireNonNull(cancel);var memory=budget.reserve(METADATA_BYTES);boolean transferred=false;
        try{byte[] scratch=new byte[SCRATCH];Path source=file(ownedSnapshot);var before=identity(source);var checked=BundleInspector.inspect(source,limits,budget,decodeBudget,scratch,cancel);var inspection=checked.inspection();Path staging=emptyManagedStaging.toAbsolutePath().normalize();parents(staging);var journals=new ArrayList<ImportedJournal>();var companions=new ArrayList<ImportedCompanion>();var allocated=new HashSet<UUID>();var sourceRecordingIds=checked.journals().keySet();long written=0;
            long maximumNewBytes=0;for(var entry:inspection.entries())if(entry.kind()!=Kind.GROUPING)maximumNewBytes=add(maximumNewBytes,add(entry.bytes(),entry.kind()==Kind.JOURNAL?256:0));require(maximumNewBytes<=limits.maxOperationBytes(),"TRANSPORT_LIMIT","Import staging exceeds admitted operation bytes");
            for(var entry:inspection.entries()){cancel.check();if(entry.kind()==Kind.GROUPING)continue;
                if(entry.kind()==Kind.JOURNAL){UUID local=Objects.requireNonNull(recordingIds.get(),"Local recording UUID allocator returned null");require(!sourceRecordingIds.contains(local)&&allocated.add(local),"IMPORT_IDENTITY","Local recording UUID is reused or equals an input recording UUID");Path path=staging.resolve(local+".eprj");var target=output(outputs,path);var info=entry.journal();var proof=info.mode()==JournalMode.RECOVERED_PREFIX?new PrefixIdentity(info.recordingId(),entry.bytes(),entry.sha256()):null;var slice=new JournalOps.Source(source,entry.payloadOffset(),entry.bytes(),info.mode(),proof);var imported=JournalOps.reheader(slice,checked.journals().get(entry.contentId()),target,local,limits,budget,decodeBudget,scratch,cancel);written=add(written,imported.bytes());journals.add(new ImportedJournal(entry.contentId(),local,path,imported));}
                else{String suffix=entry.kind()==Kind.RAW_SUMMARY?".combat.json":".notes.json";Path path=staging.resolve(entry.contentId()+suffix);Bytes hash=copyTo(source,entry.payloadOffset(),entry.bytes(),output(outputs,path),scratch,cancel);require(hash.equals(entry.sha256()),"SOURCE_CHANGED","Copied companion differs from its validated source");written=add(written,entry.bytes());companions.add(new ImportedCompanion(entry.kind(),entry.contentId(),path,entry.bytes(),hash));}
                require(written<=limits.maxOperationBytes(),"TRANSPORT_LIMIT","Import exceeds admitted operation bytes");
            }
            unchanged(source,before);require(hash(source,limits.maxOperationBytes(),scratch,cancel).equals(inspection.sha256()),"SOURCE_CHANGED","Import source content changed");var result=new Imported(inspection.grouping(),journals,companions,inspection.bytes(),inspection.sha256(),new MetadataLease(memory));transferred=true;return result;
        }finally{if(!transferred)memory.close();}
    }
    /** Internal/test compatibility. Root uses the OutputTarget/OutputFactory overload to retain native leaf ownership. */
    public Exported exportBundle(BundleSource source,Path createNewDestination,Privacy privacy,Path emptyWorkingDirectory,Cancellation cancel)throws IOException{
        try(var outputs=new NioOutputs()){return exportInternal(source,()->output(outputs,createNewDestination.toAbsolutePath().normalize()),privacy,emptyWorkingDirectory,outputs,cancel);}
    }
    public Exported exportBundle(BundleSource source,OutputTarget destination,Privacy privacy,Path emptyWorkingDirectory,OutputFactory stagingOutputs,Cancellation cancel)throws IOException{
        Objects.requireNonNull(destination);return exportInternal(source,()->destination,privacy,emptyWorkingDirectory,stagingOutputs,cancel);
    }
    @FunctionalInterface private interface Destination {OutputTarget get()throws IOException;}
    private record Prepared(Kind kind,UUID id,Path path,byte[] literal,long bytes,Bytes hash,JournalMode mode){}
    private Exported exportInternal(BundleSource source,Destination destination,Privacy requested,Path emptyWorkingDirectory,OutputFactory outputs,Cancellation cancel)throws IOException{
        Objects.requireNonNull(source);Objects.requireNonNull(requested);Objects.requireNonNull(outputs);Objects.requireNonNull(cancel);
        try(var memory=budget.reserve(METADATA_BYTES)){cancel.check();byte[] scratch=new byte[SCRATCH];Privacy privacy=requested==Privacy.HIDE_NAMES_HOST_TEXT||source.grouping().privacy()==Privacy.HIDE_NAMES_HOST_TEXT?Privacy.HIDE_NAMES_HOST_TEXT:Privacy.ORIGINAL;var verified=new ArrayList<JournalOps.Verified>();var slices=new ArrayList<JournalOps.Source>();var ids=new HashSet<UUID>();var sourceIds=new HashSet<UUID>(GroupingCodec.sources(source.grouping()));var inputIdentities=new HashMap<Path,Identity>();
            for(var item:source.journals()){Path path=file(item.path());var identity=identity(path);inputIdentities.put(path,identity);var slice=new JournalOps.Source(path,0,identity.size(),item.mode(),item.expectedPrefix());var journal=JournalOps.inspect(slice,limits,budget,decodeBudget,scratch,cancel);require(ids.add(journal.info().recordingId()),"BUNDLE_DUPLICATE","Duplicate source recording UUID");sourceIds.addAll(journal.info().sourceMatchIds());require(sourceIds.size()<=MAX_SOURCES,"BUNDLE_LIMIT","Source match cap");if(privacy==Privacy.HIDE_NAMES_HOST_TEXT)PrivacyRewriter.preflight(slice,limits,budget,decodeBudget,cancel);verified.add(journal);slices.add(slice);}
            Grouping grouping=privacy==Privacy.HIDE_NAMES_HOST_TEXT?GroupingCodec.privateCopy(source.grouping()):source.grouping();var binding=new HashMap<UUID,JournalOps.Verified>();for(var v:verified)binding.put(v.info().recordingId(),v);BundleInspector.validateGrouping(grouping,binding);byte[] metadata=GroupingCodec.encode(grouping);var entries=new ArrayList<Prepared>();entries.add(new Prepared(Kind.GROUPING,grouping.manifest().viewId(),null,metadata,metadata.length,new Bytes(digest().digest(metadata)),JournalMode.COMPLETE));Path working=privacy==Privacy.HIDE_NAMES_HOST_TEXT?emptyDirectory(emptyWorkingDirectory):null;
            for(int i=0;i<slices.size();i++){cancel.check();var info=verified.get(i).info();Path path=slices.get(i).path();if(privacy==Privacy.HIDE_NAMES_HOST_TEXT){path=working.resolve(info.recordingId()+".eprj");info=PrivacyRewriter.rewrite(slices.get(i),verified.get(i),output(outputs,path),limits,budget,decodeBudget,scratch,cancel);}entries.add(new Prepared(Kind.JOURNAL,info.recordingId(),path,null,info.bytes(),info.sha256(),info.mode()));}
            var companionIds=new HashSet<String>();if(privacy==Privacy.ORIGINAL)for(var item:source.companions()){cancel.check();require(companionIds.add(item.kind()+"/"+item.sourceMatchId()),"BUNDLE_DUPLICATE","Duplicate companion identity");sourceIds.add(item.sourceMatchId());require(sourceIds.size()<=MAX_SOURCES,"BUNDLE_LIMIT","Source match cap");Path path=file(item.path());var identity=identity(path);inputIdentities.put(path,identity);long cap=item.kind()==Kind.RAW_SUMMARY?SUMMARY_LIMIT:NOTES_LIMIT;require(identity.size()<=cap,"COMPANION_LIMIT","Companion exceeds byte cap");try(var input=read(path,cancel)){CompanionValidator.validate(item.kind(),item.sourceMatchId(),new BundleInspector.SliceInput(input,0,identity.size(),cancel),budget,cancel);}entries.add(new Prepared(item.kind(),item.sourceMatchId(),path,null,identity.size(),hash(path,cap,scratch,cancel),JournalMode.COMPLETE));}
            require(entries.size()<=MAX_ENTRIES,"BUNDLE_LIMIT","Bundle entry count cap");long total=72;for(var entry:entries)total=add(total,add(64,entry.bytes()));require(total<=limits.maxOperationBytes(),"TRANSPORT_LIMIT","Export exceeds admitted bytes");OutputTarget target=destination.get();require(target.channel().isOpen()&&target.channel().size()==0&&target.channel().position()==0,"TRANSPORT_OUTPUT","Destination must be the held empty CREATE_NEW leaf");file(target.path());var checksum=digest();var header=ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN);header.put(BundleInspector.MAGIC).putShort((short)1).putShort((short)32).putInt(0).putInt(entries.size()).putLong(total).putInt(0);write(target.channel(),ByteBuffer.wrap(header.array()),cancel);checksum.update(header.array());
            for(var entry:entries){cancel.check();var h=ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN);h.put((byte)entry.kind().id()).put((byte)(entry.kind()==Kind.JOURNAL&&entry.mode()==JournalMode.RECOVERED_PREFIX?1:0)).putShort((short)64);uuid(h,entry.id());h.putLong(entry.bytes()).put(entry.hash().array()).putInt(0);write(target.channel(),ByteBuffer.wrap(h.array()),cancel);checksum.update(h.array());if(entry.literal()!=null){write(target.channel(),ByteBuffer.wrap(entry.literal()),cancel);checksum.update(entry.literal());}else try(var input=read(entry.path(),cancel)){copy(input,0,entry.bytes(),target.channel(),checksum,scratch,cancel);}}
            byte[] trailer=new byte[40];System.arraycopy(checksum.digest(),0,trailer,0,32);System.arraycopy(BundleInspector.END,0,trailer,32,8);write(target.channel(),ByteBuffer.wrap(trailer),cancel);target.force().run();require(target.channel().size()==total,"TRANSPORT_OUTPUT","Output length differs");for(var input:inputIdentities.entrySet())unchanged(input.getKey(),input.getValue());var checked=BundleInspector.inspect(target.path(),limits,budget,decodeBudget,scratch,cancel).inspection();var warnings=new ArrayList<>(checked.warnings());if(privacy==Privacy.HIDE_NAMES_HOST_TEXT&&!warnings.contains("RAW_SUMMARIES_AND_NOTES_OMITTED"))warnings.add("RAW_SUMMARIES_AND_NOTES_OMITTED");return new Exported(target.path(),total,checked.sha256(),privacy,warnings);
        }
    }
}
