package dev.expertpvp.replay.storage;

import dev.expertpvp.replay.model.EprjModel.*;
import java.io.ByteArrayOutputStream;
import java.nio.*;
import java.nio.charset.*;
import java.util.*;

/** Independent bounded little-endian primitives, with canonical checked varints. */
final class EprjBinary {
    private EprjBinary(){}
    @FunctionalInterface interface Put<T>{void write(W out,T value)throws EprjException;}
    @FunctionalInterface interface Get<T>{T read(R in)throws EprjException;}
    static void require(boolean ok,String message)throws EprjException{if(!ok)throw new EprjException("INVALID_DATA",message);}
    static void positive(long value,String field)throws EprjException{require(value>0,field+" must be positive");}
    static void finite(double value)throws EprjException{require(Double.isFinite(value),"Non-finite numeric value");}
    static final class W {
        final ByteArrayOutputStream out=new ByteArrayOutputStream();
        void u8(int n)throws EprjException{require(n>=0&&n<=255,"u8 overflow");room(1);out.write(n);}
        void u16(int n)throws EprjException{require(n>=0&&n<=65535,"u16 overflow");raw16(n);}
        void i16(int n)throws EprjException{require(n>=Short.MIN_VALUE&&n<=Short.MAX_VALUE,"i16 overflow");raw16(n);}
        private void raw16(int n)throws EprjException{room(2);out.write(n&255);out.write(n>>>8&255);}
        void i32(int n)throws EprjException{room(4);for(int i=0;i<4;i++)out.write(n>>>(i*8)&255);}
        void i64(long n)throws EprjException{room(8);for(int i=0;i<8;i++)out.write((int)(n>>>(i*8))&255);}
        void v32(int n)throws EprjException{require(n>=0,"negative V32");rawVar(n);}
        void v64(long n)throws EprjException{require(n>=0,"negative V64");rawVar(n);}
        void z32(int n)throws EprjException{rawVar(((long)n<<1)^(n>>31));}
        void z64(long n)throws EprjException{rawVar((n<<1)^(n>>63));}
        void rawVar(long n)throws EprjException{do{int b=(int)n&127;n>>>=7;u8(n==0?b:b|128);}while(n!=0);}
        void bool(boolean value)throws EprjException{u8(value?1:0);}
        void f32(float n)throws EprjException{finite(n);i32(Float.floatToRawIntBits(n));}
        void f64(double n)throws EprjException{finite(n);i64(Double.doubleToRawLongBits(n));}
        void en(WireEnum value)throws EprjException{require(value!=null,"Missing enum");u8(value.id());}
        void uuid(UUID id)throws EprjException{require(id!=null,"Missing UUID");for(int half=0;half<2;half++){long n=half==0?id.getMostSignificantBits():id.getLeastSignificantBits();for(int i=7;i>=0;i--)u8((int)(n>>>(i*8))&255);}}
        void str(String s,int cap)throws EprjException{
            require(s!=null&&s.length()<=cap,"String exceeds byte cap");
            byte[] bytes;
            try{ByteBuffer encoded=StandardCharsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).encode(CharBuffer.wrap(s));bytes=new byte[encoded.remaining()];encoded.get(bytes);}
            catch(CharacterCodingException ex){throw new EprjException("UTF8","Invalid Unicode",ex);}
            require(bytes.length<=cap,"String exceeds UTF8 byte cap");v32(bytes.length);bytes(bytes);
        }
        void bytes(byte[] bytes)throws EprjException{room(bytes.length);out.writeBytes(bytes);}
        void bytes(Bytes bytes)throws EprjException{room(bytes.size());bytes(bytes.array());}
        void count(int n,int cap)throws EprjException{require(n>=0&&n<=cap,"Count exceeds cap "+cap);v32(n);}
        <T>void nullable(T value,Put<T> put)throws EprjException{bool(value!=null);if(value!=null)put.write(this,value);}
        <T>void list(List<T> values,int cap,Put<T> put)throws EprjException{require(values!=null,"Missing list");count(values.size(),cap);for(T v:values)put.write(this,v);}
        void room(int count)throws EprjException{require(count>=0&&count<=1_048_576-out.size(),"Payload exceeds 1 MiB");}
        byte[] array(){return out.toByteArray();}
    }
    static final class R {
        final byte[] data;final ByteBudget.Account account;int pos;long allocated;
        R(byte[] bytes)throws EprjException{this(bytes,null);}
        R(byte[] bytes,ByteBudget.Account account)throws EprjException{require(bytes!=null&&bytes.length<=1_048_576,"Payload exceeds 1 MiB");data=bytes;this.account=account;}
        int remaining(){return data.length-pos;}
        void need(int n)throws EprjException{require(n>=0&&n<=remaining(),"Truncated payload");}
        void charge(long bytes)throws EprjException{require(bytes>=0&&bytes<=96L*1024*1024-allocated,"Decoded object admission exceeds 96 MiB");if(account!=null)account.grow(bytes);allocated+=bytes;}
        int u8()throws EprjException{need(1);return data[pos++]&255;}
        int u16()throws EprjException{return u8()|u8()<<8;}
        int i16()throws EprjException{return(short)u16();}
        int i32()throws EprjException{need(4);int n=0;for(int i=0;i<4;i++)n|=(data[pos++]&255)<<(i*8);return n;}
        long i64()throws EprjException{need(8);long n=0;for(int i=0;i<8;i++)n|=(long)(data[pos++]&255)<<(i*8);return n;}
        long rawVar(int max)throws EprjException{
            long n=0;for(int i=0;i<max;i++){int b=u8();if(i==9)require((b&254)==0,"u64 overflow");if(i==4&&max==5)require((b&240)==0,"u32 overflow");n|=(long)(b&127)<<(7*i);if((b&128)==0){require(i==0||(b&127)!=0,"Overlong varint");return n;}}
            throw new EprjException("VARINT","Truncated/overflow varint");
        }
        int v32()throws EprjException{long n=rawVar(5);require(n<=Integer.MAX_VALUE,"Semantic V32 overflow");return(int)n;}
        long v64()throws EprjException{long n=rawVar(10);require(n>=0,"Semantic V64 exceeds Long.MAX_VALUE");return n;}
        int z32()throws EprjException{long n=rawVar(5);return(int)((n>>>1)^-(n&1));}
        long z64()throws EprjException{long n=rawVar(10);return(n>>>1)^-(n&1);}
        boolean bool()throws EprjException{int n=u8();require(n<=1,"Invalid boolean");return n==1;}
        float f32()throws EprjException{float n=Float.intBitsToFloat(i32());finite(n);return n;}
        double f64()throws EprjException{double n=Double.longBitsToDouble(i64());finite(n);return n;}
        <E extends Enum<E>&WireEnum>E en(Class<E> type)throws EprjException{int id=u8();for(E e:type.getEnumConstants())if(e.id()==id)return e;throw new EprjException("ENUM","Unknown "+type.getSimpleName()+" value "+id);}
        UUID uuid()throws EprjException{charge(64);long[] halves=new long[2];for(int h=0;h<2;h++)for(int i=0;i<8;i++)halves[h]=(halves[h]<<8)|u8();return new UUID(halves[0],halves[1]);}
        String str(int cap)throws EprjException{
            int count=v32();require(count<=cap,"String exceeds cap");need(count);charge(80L+count*4L);
            try{String s=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(data,pos,count)).toString();pos+=count;return s;}
            catch(CharacterCodingException ex){throw new EprjException("UTF8","Invalid UTF8",ex);}
        }
        Bytes bytes(int n)throws EprjException{need(n);charge(n*3L+64L);Bytes b=new Bytes(Arrays.copyOfRange(data,pos,pos+n));pos+=n;return b;}
        int count(int cap,int minimumBytes)throws EprjException{int n=v32();require(n<=cap&&(minimumBytes==0||n<=remaining()/minimumBytes),"Impossible count or count cap");charge(n*16L);return n;}
        <T>T nullable(Get<T> get)throws EprjException{return bool()?get.read(this):null;}
        <T>List<T> list(int cap,int min,Get<T> get)throws EprjException{int n=count(cap,min);List<T> values=new ArrayList<>(n);for(int i=0;i<n;i++)values.add(get.read(this));return List.copyOf(values);}
        void end()throws EprjException{require(remaining()==0,"Trailing payload bytes");}
    }
}
