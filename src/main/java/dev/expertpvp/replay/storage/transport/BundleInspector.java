package dev.expertpvp.replay.storage.transport;

import dev.expertpvp.replay.model.EprjModel.Bytes;
import dev.expertpvp.replay.storage.*;
import java.io.*;
import java.nio.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import static dev.expertpvp.replay.storage.transport.TransportModel.*;
import static dev.expertpvp.replay.storage.transport.TransportIo.*;

final class BundleInspector {
    static final byte[] MAGIC={0x45,0x50,0x52,0x42,0x0D,0x0A,0x1A,0x0A},END={0x45,0x50,0x52,0x42,0x45,0x4E,0x44,0x31};
    static final String RETAINED_TELEMETRY_WARNING="RAW_COMBAT_TELEMETRY_RETAINED: ping, clicks, hits, damage, health, cooldowns, distance and timing remain reconstructable";
    record Checked(Inspection inspection,Map<UUID,JournalOps.Verified> journals){}
    private BundleInspector(){}
    static Checked inspect(Path path,TransportLimits limits,ByteBudget budget,EprjDecodeBudget decodeBudget,byte[] scratch,Cancellation cancel)throws IOException{
        var before=identity(path);require(before.size()<=limits.maxOperationBytes(),"TRANSPORT_LIMIT","Input exceeds operation admission");Bytes fullHash=hash(path,limits.maxOperationBytes(),scratch,cancel);
        try(var input=read(path,cancel)){
            byte[] sniff=new byte[4];readAt(input,ByteBuffer.wrap(sniff),0,cancel);
            if(Arrays.equals(sniff,new byte[]{'E','P','R','J'})){var source=new JournalOps.Source(path,0,before.size(),JournalMode.COMPLETE,null);var checked=JournalOps.inspect(source,limits,budget,decodeBudget,scratch,cancel);unchanged(path,before);var entry=new Entry(Kind.JOURNAL,checked.info().recordingId(),0,before.size(),fullHash,checked.info());return new Checked(new Inspection(Format.EPRJ,null,List.of(entry),before.size(),fullHash,List.of()),Map.of(entry.contentId(),checked));}
            require(before.size()>=72,"BUNDLE_HEADER","Truncated bundle");byte[] fixed=new byte[32];readAt(input,ByteBuffer.wrap(fixed),0,cancel);var header=ByteBuffer.wrap(fixed).order(ByteOrder.LITTLE_ENDIAN);byte[] magic=new byte[8];header.get(magic);require(Arrays.equals(magic,MAGIC)&&(header.getShort()&65535)==1&&(header.getShort()&65535)==32&&header.getInt()==0,"BUNDLE_HEADER","Unsupported bundle header");long count=Integer.toUnsignedLong(header.getInt()),total=header.getLong();require(count>=1&&count<=MAX_ENTRIES&&total==before.size()&&total>=72&&header.getInt()==0,"BUNDLE_HEADER","Invalid bundle count/total/reserved");
            long position=32;Grouping grouping=null;var entries=new ArrayList<Entry>();var keys=new HashSet<String>();var journals=new HashMap<UUID,JournalOps.Verified>();var sources=new HashSet<UUID>();int summaryCount=0,notesCount=0;
            for(int i=0;i<count;i++){cancel.check();require(position<=total-40&&64<=total-40-position,"BUNDLE_EXTENT","Truncated entry header");byte[] raw=new byte[64];readAt(input,ByteBuffer.wrap(raw),position,cancel);var h=ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);Kind kind=Kind.of(h.get()&255);int flags=h.get()&255;require((h.getShort()&65535)==64&&(kind==Kind.JOURNAL?(flags&~1)==0:flags==0),"BUNDLE_FLAGS","Unsupported entry header/flags");UUID id=uuid(h);long bytes=h.getLong();byte[] expected=new byte[32];h.get(expected);require(h.getInt()==0&&bytes>=0,"BUNDLE_ENTRY","Invalid entry length/reserved");require(keys.add(kind.name()+"/"+id),"BUNDLE_DUPLICATE","Duplicate kind/content identity");require((i==0)==(kind==Kind.GROUPING),"BUNDLE_GROUPING","Exactly one grouping must be first");long maximum=switch(kind){case GROUPING->GROUPING_LIMIT;case JOURNAL->limits.journalLimits().maxFileBytes();case RAW_SUMMARY->SUMMARY_LIMIT;case RAW_NOTES->NOTES_LIMIT;};require(bytes<=maximum,"BUNDLE_LIMIT","Entry exceeds its byte admission");long payload=add(position,64);require(payload<=total-40&&bytes<=total-40-payload,"BUNDLE_EXTENT","Entry crosses trailer/EOF");Bytes checksum=hashRange(path,payload,bytes,scratch,cancel);require(MessageDigest.isEqual(checksum.array(),expected),"BUNDLE_SHA","Entry SHA256 differs");JournalInfo info=null;
                if(kind==Kind.GROUPING){grouping=GroupingCodec.decode(new SliceInput(input,payload,bytes,cancel));require(grouping.manifest().viewId().equals(id),"BUNDLE_IDENTITY","Grouping content UUID differs");sources.addAll(GroupingCodec.sources(grouping));}
                else if(kind==Kind.JOURNAL){require(journals.size()<MAX_JOURNALS,"BUNDLE_LIMIT","Journal count cap");JournalMode mode=flags==1?JournalMode.RECOVERED_PREFIX:JournalMode.COMPLETE;var proof=mode==JournalMode.RECOVERED_PREFIX?new PrefixIdentity(id,bytes,checksum):null;var source=new JournalOps.Source(path,payload,bytes,mode,proof);var checked=JournalOps.inspect(source,limits,budget,decodeBudget,scratch,cancel);require(checked.info().recordingId().equals(id),"BUNDLE_IDENTITY","Entry UUID differs from journal header");if(grouping.privacy()==Privacy.HIDE_NAMES_HOST_TEXT)PrivacyRewriter.verifyPrivate(source,limits,budget,decodeBudget,cancel);journals.put(id,checked);info=checked.info();sources.addAll(info.sourceMatchIds());}
                else{require(grouping.privacy()!=Privacy.HIDE_NAMES_HOST_TEXT,"PRIVACY_CLAIM","Private derivative must not contain raw text companions");if(kind==Kind.RAW_SUMMARY)require(++summaryCount<=MAX_SOURCES,"BUNDLE_LIMIT","Summary count cap");else require(++notesCount<=MAX_SOURCES,"BUNDLE_LIMIT","Notes count cap");CompanionValidator.validate(kind,id,new SliceInput(input,payload,bytes,cancel),budget,cancel);sources.add(id);}
                require(sources.size()<=MAX_SOURCES,"BUNDLE_LIMIT","Distinct source match cap");entries.add(new Entry(kind,id,payload,bytes,checksum,info));position=payload+bytes;
            }
            require(position==total-40,"BUNDLE_TRAILING","Unexpected bytes before trailer");byte[] trailer=new byte[40];readAt(input,ByteBuffer.wrap(trailer),position,cancel);require(Arrays.equals(Arrays.copyOfRange(trailer,32,40),END),"BUNDLE_TRAILER","Wrong bundle end magic");var prefix=digest();copy(input,0,position,null,prefix,scratch,cancel);require(MessageDigest.isEqual(prefix.digest(),Arrays.copyOf(trailer,32)),"BUNDLE_SHA","Bundle SHA256 differs");var warnings=validateGrouping(grouping,journals);unchanged(path,before);return new Checked(new Inspection(Format.EPRB1,grouping,entries,total,fullHash,warnings),Map.copyOf(journals));
        }catch(IllegalArgumentException|IllegalStateException failure){throw new IOException("BUNDLE_INVALID",failure);}
    }
    static List<String> validateGrouping(Grouping grouping,Map<UUID,JournalOps.Verified> journals)throws IOException{
        boolean recovered=journals.values().stream().anyMatch(v->v.info().mode()==JournalMode.RECOVERED_PREFIX);require(!recovered||grouping.manifest().partial(),"RECOVERED_PARTIAL","Recovered journals require explicit partial grouping");
        boolean missing=false;for(var segment:grouping.manifest().segments()){var verified=journals.get(segment.recordingId());if(verified==null){missing=true;continue;}require(verified.info().mode()!=JournalMode.RECOVERED_PREFIX||segment.partial(),"RECOVERED_PARTIAL","Recovered segment cannot claim complete coverage");require(verified.info().sourceMatchIds().contains(segment.sourceMatchId()),"BUNDLE_BINDING","Segment refers to an unobserved source match");require(verified.firstSeq()!=null&&segment.startUs()>=verified.firstUs()&&segment.endUs()<=verified.lastUs()&&segment.firstEventSeq()>=verified.firstSeq()&&segment.lastEventSeq()<=verified.lastSeq(),"BUNDLE_BINDING","Segment range exceeds its journal");}
        if(grouping.privacy()==Privacy.HIDE_NAMES_HOST_TEXT)require(GroupingCodec.isPrivateCopy(grouping),"PRIVACY_CLAIM","Private grouping contains free profile/reason labels");var warnings=new ArrayList<String>();if(missing)warnings.add("MISSING_JOURNAL_REFERENCES: unresolved source recording IDs must stay in the import namespace, never resolve against the global catalog");if(grouping.privacy()==Privacy.HIDE_NAMES_HOST_TEXT){warnings.add("UUIDS_REMAIN_LINKABLE");warnings.add(RETAINED_TELEMETRY_WARNING);warnings.add("RAW_SUMMARIES_AND_NOTES_OMITTED");}return List.copyOf(warnings);
    }
    static final class SliceInput extends InputStream {
        private final SeekableByteChannel input;private final Cancellation cancel;private long at,remaining;
        SliceInput(SeekableByteChannel input,long offset,long length,Cancellation cancel){this.input=input;at=offset;remaining=length;this.cancel=cancel;}
        @Override public int read()throws IOException{byte[] b=new byte[1];int n=read(b,0,1);return n<0?-1:b[0]&255;}
        @Override public int read(byte[] bytes,int offset,int length)throws IOException{cancel.check();if(length==0)return 0;if(remaining==0)return -1;int count=(int)Math.min(length,remaining);readAt(input,ByteBuffer.wrap(bytes,offset,count),at,cancel);at+=count;remaining-=count;return count;}
        @Override public void close(){remaining=0;}
    }
}
