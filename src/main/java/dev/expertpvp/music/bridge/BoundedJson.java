package dev.expertpvp.music.bridge;

import java.math.BigDecimal;
import java.util.*;

/** Small research-only JSON codec. Strict syntax, duplicates and bounded nesting/items. */
public final class BoundedJson {
    private BoundedJson() {}
    public static Map<String,Object> object(String text) {
        Parser parser=new Parser(text);Object value=parser.value(0);parser.space();
        if(parser.index!=text.length()||!(value instanceof Map<?,?>))throw new IllegalArgumentException("JSON_OBJECT_REQUIRED");
        @SuppressWarnings("unchecked") var result=(Map<String,Object>)value;
        return result;
    }
    public static String write(Object value) {StringBuilder out=new StringBuilder();encode(value,out,0);return out.toString();}
    private static void encode(Object value,StringBuilder out,int depth) {
        if(depth>12||out.length()>524288)throw new IllegalArgumentException("JSON_DEPTH_OR_LENGTH");
        if(value==null){out.append("null");return;}
        if(value instanceof String text){if(text.length()>262144)throw new IllegalArgumentException("JSON_STRING_BOUND");out.append('"');for(int i=0;i<text.length();i++){if(out.length()>524288)throw new IllegalArgumentException("JSON_LENGTH");char c=text.charAt(i);switch(c){case '"'->out.append("\\\"");case '\\'->out.append("\\\\");case '\n'->out.append("\\n");case '\r'->out.append("\\r");case '\t'->out.append("\\t");default->{if(c<32)out.append(String.format(Locale.ROOT,"\\u%04x",(int)c));else if(Character.isHighSurrogate(c)){if(i+1>=text.length()||!Character.isLowSurrogate(text.charAt(i+1)))throw new IllegalArgumentException("JSON_SURROGATE");out.append(c).append(text.charAt(++i));}else if(Character.isLowSurrogate(c))throw new IllegalArgumentException("JSON_SURROGATE");else out.append(c);}}}out.append('"');return;}
        if(value instanceof Boolean||value instanceof Byte||value instanceof Short||value instanceof Integer||value instanceof Long){out.append(value);return;}
        if(value instanceof BigDecimal number){String token=number.toString();if(token.length()>64||Math.abs((long)number.scale())>308)throw new IllegalArgumentException("JSON_NUMBER");out.append(token);return;}
        if(value instanceof Map<?,?> map){if(map.size()>2048)throw new IllegalArgumentException("JSON_ITEMS");out.append('{');boolean first=true;for(var row:map.entrySet()){if(!(row.getKey() instanceof String))throw new IllegalArgumentException("JSON_KEY");if(!first)out.append(',');first=false;encode(row.getKey(),out,depth+1);out.append(':');encode(row.getValue(),out,depth+1);}out.append('}');return;}
        if(value instanceof List<?> list){if(list.size()>2048)throw new IllegalArgumentException("JSON_ITEMS");out.append('[');for(int i=0;i<list.size();i++){if(i>0)out.append(',');encode(list.get(i),out,depth+1);}out.append(']');return;}
        throw new IllegalArgumentException("JSON_UNSUPPORTED_TYPE");
    }
    private static final class Parser {
        final String text;int index,items;
        Parser(String text){if(text.length()>524288)throw new IllegalArgumentException("JSON_LENGTH");this.text=text;}
        void space(){while(index<text.length()&&" \t\r\n".indexOf(text.charAt(index))>=0)index++;}
        char take(){if(index==text.length())throw new IllegalArgumentException("JSON_EOF");return text.charAt(index++);}
        boolean accept(char c){space();if(index<text.length()&&text.charAt(index)==c){index++;return true;}return false;}
        void expect(char c){if(!accept(c))throw new IllegalArgumentException("JSON_SYNTAX");}
        Object value(int depth){space();if(depth>12||++items>2048)throw new IllegalArgumentException("JSON_BOUND");if(index==text.length())throw new IllegalArgumentException("JSON_EOF");char c=text.charAt(index);
            if(c=='{'){index++;var map=new LinkedHashMap<String,Object>();if(!accept('}'))do{space();String key=string();expect(':');if(map.containsKey(key))throw new IllegalArgumentException("JSON_DUPLICATE");map.put(key,value(depth+1));if(accept('}'))return Collections.unmodifiableMap(map);expect(',');}while(true);return Collections.unmodifiableMap(map);}
            if(c=='['){index++;var list=new ArrayList<Object>();if(!accept(']'))do{list.add(value(depth+1));if(accept(']'))return Collections.unmodifiableList(list);expect(',');}while(true);return Collections.unmodifiableList(list);}
            if(c=='"')return string();for(var literal:Map.of("true",Boolean.TRUE,"false",Boolean.FALSE).entrySet())if(text.startsWith(literal.getKey(),index)){index+=literal.getKey().length();return literal.getValue();}if(text.startsWith("null",index)){index+=4;return null;}
            int start=index;if(c=='-')index++;if(index>=text.length())throw new IllegalArgumentException("JSON_NUMBER");if(text.charAt(index)=='0')index++;else{if(text.charAt(index)<'1'||text.charAt(index)>'9')throw new IllegalArgumentException("JSON_NUMBER");while(index<text.length()&&digit(text.charAt(index)))index++;}boolean decimal=false;if(index<text.length()&&text.charAt(index)=='.'){decimal=true;index++;int began=index;while(index<text.length()&&digit(text.charAt(index)))index++;if(index==began)throw new IllegalArgumentException("JSON_NUMBER");}if(index<text.length()&&"eE".indexOf(text.charAt(index))>=0){decimal=true;index++;if(index<text.length()&&"+-".indexOf(text.charAt(index))>=0)index++;int began=index;while(index<text.length()&&digit(text.charAt(index)))index++;if(index==began)throw new IllegalArgumentException("JSON_NUMBER");}String token=text.substring(start,index);if(token.length()>64)throw new IllegalArgumentException("JSON_NUMBER");if(!decimal)return Long.parseLong(token);BigDecimal result=new BigDecimal(token);if(Math.abs((long)result.scale())>308)throw new IllegalArgumentException("JSON_NUMBER");return result;
        }
        static boolean digit(char c){return c>='0'&&c<='9';}
        String string(){if(take()!='"')throw new IllegalArgumentException("JSON_STRING");StringBuilder result=new StringBuilder();boolean ended=false;while(index<text.length()){char c=take();if(c=='"'){ended=true;break;}if(c<32)throw new IllegalArgumentException("JSON_CONTROL");if(c=='\\'){c=take();switch(c){case '"','\\','/'->{}case 'b'->c='\b';case 'f'->c='\f';case 'n'->c='\n';case 'r'->c='\r';case 't'->c='\t';case 'u'->{int n=0;for(int j=0;j<4;j++){char h=take();int d=h>='0'&&h<='9'?h-'0':h>='a'&&h<='f'?h-'a'+10:h>='A'&&h<='F'?h-'A'+10:-1;if(d<0)throw new IllegalArgumentException("JSON_HEX");n=(n<<4)|d;}c=(char)n;}default->throw new IllegalArgumentException("JSON_ESCAPE");}}result.append(c);}if(!ended||result.length()>262144)throw new IllegalArgumentException("JSON_STRING_BOUND");for(int j=0;j<result.length();j++){char c=result.charAt(j);if(Character.isHighSurrogate(c)){if(++j==result.length()||!Character.isLowSurrogate(result.charAt(j)))throw new IllegalArgumentException("JSON_SURROGATE");}else if(Character.isLowSurrogate(c))throw new IllegalArgumentException("JSON_SURROGATE");}return result.toString();}
    }
}
