package dev.expertpvp.replay.storage.transport;

import com.google.gson.Strictness;
import com.google.gson.stream.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import static dev.expertpvp.replay.storage.transport.TransportIo.require;

/** Token guards run before Gson can materialize an untrusted giant token. */
final class TransportJson {
    private TransportJson(){}
    static JsonReader reader(InputStream input){var decoder=StandardCharsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT).onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT);var result=new JsonReader(new Guard(new InputStreamReader(input,decoder)));result.setStrictness(Strictness.STRICT);return result;}
    static void field(JsonReader reader,String name)throws IOException{require(reader.hasNext()&&reader.nextName().equals(name),"COMPANION_FIELD","Unknown, duplicate or missing JSON field");}
    static String text(JsonReader reader,int maximum)throws IOException{require(reader.peek()==JsonToken.STRING,"COMPANION_TYPE","Expected JSON string");String value=reader.nextString();require(value.length()<=maximum&&StandardCharsets.UTF_8.newEncoder().canEncode(value)&&value.getBytes(StandardCharsets.UTF_8).length<=maximum,"COMPANION_STRING","JSON string limit");return value;}
    static long natural(JsonReader reader)throws IOException{require(reader.peek()==JsonToken.NUMBER,"COMPANION_NUMBER","Expected natural number");String text=reader.nextString();require(text.matches("0|[1-9][0-9]{0,18}"),"COMPANION_NUMBER","Invalid natural number");try{return Long.parseLong(text);}catch(NumberFormatException failure){throw new IOException("COMPANION_NUMBER: natural number overflow",failure);}}
    static Long nullableLong(JsonReader reader)throws IOException{return nil(reader)?null:natural(reader);}
    static boolean nil(JsonReader reader)throws IOException{if(reader.peek()!=JsonToken.NULL)return false;reader.nextNull();return true;}
    static boolean bool(JsonReader reader)throws IOException{require(reader.peek()==JsonToken.BOOLEAN,"COMPANION_TYPE","Expected boolean");return reader.nextBoolean();}
    static double number(JsonReader reader)throws IOException{require(reader.peek()==JsonToken.NUMBER,"COMPANION_NUMBER","Expected finite number");double value;try{value=Double.parseDouble(reader.nextString());}catch(NumberFormatException failure){throw new IOException("COMPANION_NUMBER",failure);}require(Double.isFinite(value),"COMPANION_NUMBER","Non-finite number");return value;}
    static Double nullableDouble(JsonReader reader)throws IOException{return nil(reader)?null:number(reader);}
    static UUID uuid(JsonReader reader,boolean nullable)throws IOException{if(nullable&&nil(reader))return null;String value=text(reader,36);try{UUID id=UUID.fromString(value);require(id.toString().equals(value),"COMPANION_UUID","Noncanonical UUID");return id;}catch(IllegalArgumentException failure){throw new IOException("COMPANION_UUID",failure);}}
    static <T extends Enum<T>> T en(JsonReader reader,Class<T> type)throws IOException{try{return Enum.valueOf(type,text(reader,64));}catch(IllegalArgumentException failure){throw new IOException("COMPANION_ENUM",failure);}}
    static void end(JsonReader reader)throws IOException{require(reader.peek()==JsonToken.END_DOCUMENT,"COMPANION_TRAILING","Trailing JSON content");}
    private static final class Guard extends FilterReader {
        private boolean string,escaped;private int stringChars,depth,numberChars;
        Guard(Reader reader){super(reader);}
        private void inspect(int c)throws IOException{
            if(c<0)return;if(string){if(++stringChars>32768)throw new IOException("COMPANION_TOKEN_LIMIT");if(escaped){escaped=false;return;}if(c=='\\'){escaped=true;return;}if(c=='\"')string=false;return;}
            if(c=='\"'){string=true;stringChars=numberChars=0;return;}if(c=='{'||c=='['){if(++depth>16)throw new IOException("COMPANION_DEPTH");}else if(c=='}'||c==']')depth--;
            if(c>='0'&&c<='9'||c=='-'||c=='+'||c=='.'||c=='e'||c=='E'){if(++numberChars>64)throw new IOException("COMPANION_NUMBER_LIMIT");}else numberChars=0;
        }
        @Override public int read()throws IOException{int c=super.read();inspect(c);return c;}
        @Override public int read(char[] chars,int offset,int length)throws IOException{int count=super.read(chars,offset,length);for(int i=0;i<count;i++)inspect(chars[offset+i]);return count;}
    }
}
