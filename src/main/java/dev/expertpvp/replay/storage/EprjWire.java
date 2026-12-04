package dev.expertpvp.replay.storage;

import dev.expertpvp.replay.model.EprjModel.*;
import java.io.ByteArrayOutputStream;
import java.nio.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.zip.*;
import static dev.expertpvp.replay.model.EprjModel.*;
import static dev.expertpvp.replay.storage.EprjBinary.*;

/** Own strict EPRJ framing and typed payload boundary. No Minecraft, file IO or live context. */
public final class EprjWire {
    private EprjWire(){}
    public static byte[] encodeHeader(Header header)throws EprjException{
        require(header!=null&&header.recordingId()!=null,"Missing file header");
        require(header.requiredFlags()==SCHEMA_FLAGS,"Unsupported required features");require(header.protocolId()>=0,"Protocol u32 overflow");
        ByteBuffer b=ByteBuffer.allocate(HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        b.put(new byte[]{'E','P','R','J'}).putShort((short)1).putShort((short)0).putInt(64).putInt(header.requiredFlags());
        b.order(ByteOrder.BIG_ENDIAN).putLong(header.recordingId().getMostSignificantBits()).putLong(header.recordingId().getLeastSignificantBits());
        b.order(ByteOrder.LITTLE_ENDIAN).putLong(header.createdMillis()).putInt(1000).putInt(header.protocolId());
        return b.array();
    }
    public static Header decodeHeader(byte[] bytes)throws EprjException{
        require(bytes!=null&&bytes.length==64,"File header must be exactly 64 bytes");
        ByteBuffer b=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        require(b.get()=='E'&&b.get()=='P'&&b.get()=='R'&&b.get()=='J',"Wrong EPRJ magic");
        int major=b.getShort()&65535,minor=b.getShort()&65535;
        require(major==1&&minor==0,"Unsupported EPRJ major/minor");require(b.getInt()==64,"Wrong header length");
        int flags=b.getInt();require(flags==SCHEMA_FLAGS,"Unknown/missing required feature flags");
        b.order(ByteOrder.BIG_ENDIAN);UUID uuid=new UUID(b.getLong(),b.getLong());b.order(ByteOrder.LITTLE_ENDIAN);
        long created=b.getLong();require(b.getInt()==1000,"Unsupported time unit");int protocol=b.getInt();require(protocol>=0,"Protocol unsigned overflow");
        while(b.hasRemaining())require(b.get()==0,"Nonzero reserved header byte");return new Header(uuid,created,protocol,flags);
    }
    public static byte[] encodePayload(FrameType type,Payload payload)throws EprjException{return encodePayload(type,payload,0);}
    public static byte[] encodePayload(FrameType type,Payload payload,long baseTimeUs)throws EprjException{
        require(type!=null&&payload!=null&&baseTimeUs>=0,"Missing payload/type/base time");return EprjPayload.encode(type,payload,baseTimeUs);
    }
    public static Payload decodePayload(FrameType type,byte[] bytes,long baseTimeUs)throws EprjException{
        require(type!=null&&baseTimeUs>=0,"Missing payload type or negative time");return EprjPayload.decode(type,bytes,baseTimeUs);
    }
    public static SectionPage pageWithDigest(SectionPage page)throws EprjException{return EprjPayload.pageWithDigest(page);}
    public static void verifyPage(SectionPage page)throws EprjException{EprjPayload.verifyPage(page);}
    public static boolean requires(FrameType type){return type!=FrameType.VISUAL_EVENTS&&type!=FrameType.USER_MARKERS;}
    public static byte[] encodeFrame(Frame frame,boolean compress)throws EprjException{
        require(frame!=null&&frame.type()!=null&&frame.sequence()>=0&&frame.baseTimeUs()>=0,"Invalid frame context");
        require(!requires(frame.type())||frame.required(),"Known required frame marked optional");
        byte[] decoded=encodePayload(frame.type(),frame.payload(),frame.baseTimeUs()),stored=decoded;int codec=0;
        if(compress&&decoded.length>0){byte[] zipped=deflate(decoded);if(zipped.length<decoded.length){stored=zipped;codec=1;}}
        require(stored.length<=MAX_FRAME_BYTES&&decoded.length<=MAX_FRAME_BYTES,"Frame byte cap");
        byte[] result=new byte[32+stored.length];ByteBuffer h=ByteBuffer.wrap(result).order(ByteOrder.LITTLE_ENDIAN);
        h.putInt(stored.length).putInt(decoded.length).putShort((short)frame.type().id()).put((byte)codec).put((byte)(frame.required()?1:0))
            .putLong(frame.sequence()).putLong(frame.baseTimeUs());
        System.arraycopy(stored,0,result,32,stored.length);CRC32C crc=new CRC32C();crc.update(result,0,28);crc.update(result,32,stored.length);h.putInt((int)crc.getValue());return result;
    }
    public static Frame decodeFrame(byte[] bytes)throws EprjException{return decodeFrame(bytes,null);}
    /** Caller owns account lifetime, including failure cleanup and all published frame leases. */
    public static Frame decodeFrame(byte[] bytes,ByteBudget.Account account)throws EprjException{return decodeFrame(bytes,account,null,()->false);}
    static Frame decodeFrame(byte[] bytes,ByteBudget.Account account,EprjDecodeBudget decodeBudget,BooleanSupplier cancelled)throws EprjException{
        Objects.requireNonNull(cancelled);
        require(bytes!=null&&bytes.length>=32&&bytes.length<=32+MAX_FRAME_BYTES,"Invalid frame length");
        if(account!=null)account.grow(128);
        ByteBuffer b=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        int stored=b.getInt(),decoded=b.getInt(),rawType=b.getShort()&65535,codec=b.get()&255,flags=b.get()&255;
        long sequence=b.getLong(),baseTime=b.getLong();int expectedCrc=b.getInt();
        require(stored>=0&&stored<=MAX_FRAME_BYTES&&decoded>=0&&decoded<=MAX_FRAME_BYTES,"Frame allocation cap");
        require(bytes.length==32+stored&&sequence>=0&&baseTime>=0&&(flags&~1)==0,"Invalid framing/sequence/time/flags");
        CRC32C crc=new CRC32C();crc.update(bytes,0,28);crc.update(bytes,32,stored);require((int)crc.getValue()==expectedCrc,"CRC32C mismatch");
        require(codec<=1,"Unsupported frame codec");if(codec==0)require(stored==decoded,"RAW lengths differ");
        FrameType type=null;for(FrameType candidate:FrameType.values())if(candidate.id()==rawType)type=candidate;
        if(decodeBudget!=null)decodeBudget.charge(stored,type==null?stored:decoded,type!=null&&codec==1);
        if(type==null){require((flags&1)==0,"Unknown required frame type");if(account!=null)account.grow(stored*2L+64);return new Frame(sequence,baseTime,null,false,new UnknownPayload(rawType,codec,decoded,new Bytes(Arrays.copyOfRange(bytes,32,bytes.length))));}
        require((flags&1)!=0||!requires(type),"Known required frame marked optional");
        byte[] payload;
        if(codec==0){require(stored==decoded,"RAW lengths differ");if(account!=null)account.grow(decoded+24L);payload=Arrays.copyOfRange(bytes,32,bytes.length);}
        else payload=inflate(bytes,32,stored,decoded,account,cancelled);
        return new Frame(sequence,baseTime,type,(flags&1)!=0,EprjPayload.decode(type,payload,baseTime,account));
    }
    private static byte[] deflate(byte[] bytes)throws EprjException{
        Deflater deflater=new Deflater();try{
            deflater.setInput(bytes);deflater.finish();byte[] scratch=new byte[8192];ByteArrayOutputStream out=new ByteArrayOutputStream();
            while(!deflater.finished()){int n=deflater.deflate(scratch);require(n>0,"Deflate made no progress");if(n>MAX_FRAME_BYTES-out.size())return bytes;out.write(scratch,0,n);}return out.toByteArray();
        }finally{deflater.end();}
    }
    private static byte[] inflate(byte[] bytes,int offset,int stored,int decoded,ByteBudget.Account account,BooleanSupplier cancelled)throws EprjException{
        Inflater inflater=new Inflater();try{
            checkCancelled(cancelled);inflater.setInput(bytes,offset,stored);if(account!=null)account.grow(decoded+64L);byte[] output=new byte[decoded];int cursor=0;
            while(cursor<decoded){checkCancelled(cancelled);int n=inflater.inflate(output,cursor,decoded-cursor);if(n==0)break;cursor+=n;}
            require(cursor==decoded,"Deflate output shorter than declaration");
            if(!inflater.finished()){checkCancelled(cancelled);byte[] probe=new byte[1];require(inflater.inflate(probe)==0&&inflater.finished(),"Deflate exceeds decoded limit or incomplete stream");}
            require(inflater.finished()&&inflater.getRemaining()==0&&!inflater.needsDictionary(),"Deflate trailing data/dictionary/incomplete stream");return output;
        }catch(DataFormatException ex){throw new EprjException("DEFLATE","Invalid compressed payload",ex);}finally{inflater.end();}
    }
    private static void checkCancelled(BooleanSupplier cancelled)throws EprjException{
        if(cancelled.getAsBoolean()||Thread.currentThread().isInterrupted())throw new EprjException("CANCELLED","Replay decompression cancelled");
    }
}
