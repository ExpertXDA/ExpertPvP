package dev.expertpvp.i18n;

import com.google.gson.JsonParser;
import net.minecraft.locale.Language;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Runtime locale lookup, including an English fallback before client language resources are ready. */
public final class UiText {
    private static final Map<String,String> ENGLISH=read("lang/en_us.json");
    private static final Map<String,String> ALIASES=read("ui-aliases.json");
    private static final List<String> PREFIXES=ALIASES.keySet().stream().filter(s->s.length()>=8)
        .sorted(Comparator.comparingInt(String::length).reversed()).toList();
    private UiText(){}
    public static String tr(String key){return Language.getInstance().getOrDefault(key,ENGLISH.getOrDefault(key,key));}
    /** Presentation of older archived methods; never rewrites archive text or user-authored notes. */
    public static String localize(String text){
        if(text==null)return "";String exact=ALIASES.get(text);if(exact!=null)return tr(exact);
        for(String source:PREFIXES)if(text.startsWith(source))return tr(ALIASES.get(source))+localize(text.substring(source.length()));
        return text;
    }
    private static Map<String,String> read(String relative){
        try(var input=UiText.class.getResourceAsStream("/assets/expertpvp/"+relative)){
            if(input==null)throw new IllegalStateException("Missing UI language resource: "+relative);
            try(var reader=new InputStreamReader(input,StandardCharsets.UTF_8)){
                var values=new HashMap<String,String>();JsonParser.parseReader(reader).getAsJsonObject().entrySet()
                    .forEach(entry->values.put(entry.getKey(),entry.getValue().getAsString()));return Map.copyOf(values);
            }
        }catch(IOException failure){throw new UncheckedIOException(failure);}
    }
}
