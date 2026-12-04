package dev.expertpvp.replay.storage;

import java.util.*;
import static dev.expertpvp.replay.storage.EprjBinary.*;

/** Small bounded JSON validator; no polymorphic mapper, network, or object deserialization. */
final class EprjMeta {
    private EprjMeta(){}
    static void validate(String json)throws EprjException{
        require(json!=null&&json.length()<=65536,"META length");Parser p=new Parser(json);Object value=p.value(0);p.ws();require(p.pos==json.length(),"Trailing META JSON");require(value instanceof Map<?,?>,"META must be object");Map<?,?> meta=(Map<?,?>)value;
        Set<String> allowed=Set.of("gameVersion","modVersion","formatFeatures","dictionaryVersion","capturePolicy","privacyFlags","serverProfileId","host","resourcePackHashes");
        for(Object key:meta.keySet())require(allowed.contains(key),"Unknown META key");
        require("1.21.11".equals(meta.get("gameVersion")),"Unsupported Minecraft version");
        require(meta.get("modVersion") instanceof String s&&s.matches("[A-Za-z0-9.+_-]{1,256}"),"Invalid modVersion");
        require(meta.get("dictionaryVersion") instanceof Long version&&version==1,"Unsupported dictionaryVersion");
        require(List.of("payload-schema-1").equals(meta.get("formatFeatures")),"Unsupported formatFeatures");
        require("CLIENT_OBSERVED_BOUNDED".equals(meta.get("capturePolicy")),"Invalid capturePolicy");
        require(meta.get("privacyFlags") instanceof Map<?,?>,"Missing privacyFlags");Map<?,?> privacy=(Map<?,?>)meta.get("privacyFlags");
        for(String key:List.of("recordChat","recordTokens","recordHiddenInventories","uploadTelemetry"))require(Boolean.FALSE.equals(privacy.get(key)),"Unsupported private-data policy");
        for(Object key:privacy.keySet())require(Set.of("recordChat","recordTokens","recordHiddenInventories","uploadTelemetry","anonymized").contains(key),"Unknown privacy flag");
        if(privacy.containsKey("anonymized"))require(privacy.get("anonymized") instanceof Boolean,"Invalid anonymized flag");
        if(meta.containsKey("serverProfileId"))require(meta.get("serverProfileId") instanceof String s&&s.matches("[A-Za-z0-9_.:-]{1,256}"),"Invalid serverProfileId");
        if(meta.containsKey("host"))require(meta.get("host") instanceof String s&&s.matches("[A-Za-z0-9_.:\\[\\]-]{1,255}"),"META host cannot contain URL or path");
        if(meta.containsKey("resourcePackHashes")){require(meta.get("resourcePackHashes") instanceof List<?>,"Invalid pack hashes");for(Object hash:(List<?>)meta.get("resourcePackHashes"))require(hash instanceof String s&&s.matches("[a-fA-F0-9]{64}"),"Invalid pack SHA256");}
    }
    private static final class Parser {
        final String text;int pos;Parser(String text){this.text=text;}
        void ws(){while(pos<text.length()&&" \t\r\n".indexOf(text.charAt(pos))>=0)pos++;}
        char take()throws EprjException{require(pos<text.length(),"Truncated JSON");return text.charAt(pos++);}
        boolean accept(char c){ws();if(pos<text.length()&&text.charAt(pos)==c){pos++;return true;}return false;}
        void expect(char c)throws EprjException{require(accept(c),"Expected JSON "+c);}
        Object value(int depth)throws EprjException{
            require(depth<=8,"META depth exceeds 8");ws();require(pos<text.length(),"Truncated JSON value");char c=text.charAt(pos);
            if(c=='{'){pos++;Map<String,Object> map=new LinkedHashMap<>();if(accept('}'))return map;do{require(map.size()<256,"META collection cap");ws();String key=string();require(!map.containsKey(key),"Duplicate JSON key");expect(':');map.put(key,value(depth+1));}while(accept(','));expect('}');return map;}
            if(c=='['){pos++;List<Object> list=new ArrayList<>();if(accept(']'))return list;do{require(list.size()<256,"META collection cap");list.add(value(depth+1));}while(accept(','));expect(']');return list;}
            if(c=='"')return string();if(text.startsWith("true",pos)){pos+=4;return true;}if(text.startsWith("false",pos)){pos+=5;return false;}if(text.startsWith("null",pos)){pos+=4;return null;}
            int start=pos;if(c=='-')pos++;require(pos<text.length(),"Truncated number");if(text.charAt(pos)=='0')pos++;else{require(text.charAt(pos)>='1'&&text.charAt(pos)<='9',"Invalid JSON number");while(pos<text.length()&&digit(text.charAt(pos)))pos++;}
            if(pos<text.length()&&text.charAt(pos)=='.'){pos++;int fraction=pos;while(pos<text.length()&&digit(text.charAt(pos)))pos++;require(pos>fraction,"Empty fraction");}
            if(pos<text.length()&&(text.charAt(pos)=='e'||text.charAt(pos)=='E')){pos++;if(pos<text.length()&&(text.charAt(pos)=='+'||text.charAt(pos)=='-'))pos++;int exponent=pos;while(pos<text.length()&&digit(text.charAt(pos)))pos++;require(pos>exponent,"Empty exponent");}
            String number=text.substring(start,pos);require(number.length()<=64,"JSON numeric token cap");try{if(number.indexOf('.')<0&&number.indexOf('e')<0&&number.indexOf('E')<0)return Long.parseLong(number);double n=Double.parseDouble(number);finite(n);return n;}catch(NumberFormatException ex){throw new EprjException("JSON","Numeric overflow",ex);}
        }
        String string()throws EprjException{
            require(take()=='"',"JSON object key must be string");StringBuilder result=new StringBuilder();boolean closed=false;
            while(pos<text.length()){char c=take();if(c=='"'){closed=true;break;}require(c>=32,"Control character in JSON string");if(c=='\\'){char escape=take();switch(escape){case '"','\\','/'->result.append(escape);case 'b'->result.append('\b');case 'f'->result.append('\f');case 'n'->result.append('\n');case 'r'->result.append('\r');case 't'->result.append('\t');case 'u'->{int code=0;for(int i=0;i<4;i++){char h=take();int hex=h>='0'&&h<='9'?h-'0':h>='a'&&h<='f'?h-'a'+10:h>='A'&&h<='F'?h-'A'+10:-1;require(hex>=0,"Bad ASCII Unicode escape");code=code*16+hex;}result.append((char)code);}default->throw new EprjException("JSON","Bad escape");}}else result.append(c);require(result.length()<=4096,"META string cap");}
            require(closed,"Unclosed JSON string");String value=result.toString();for(int i=0;i<value.length();i++)if(Character.isSurrogate(value.charAt(i))){require(Character.isHighSurrogate(value.charAt(i))&&i+1<value.length()&&Character.isLowSurrogate(value.charAt(i+1)),"Unpaired JSON surrogate");i++;}return value;
        }
        private static boolean digit(char c){return c>='0'&&c<='9';}
    }
}
