package dev.expertpvp.i18n;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Pattern;
import static org.junit.jupiter.api.Assertions.*;

final class UiLocaleResourcesTest {
    private Map<String,String> resource(String path)throws IOException{
        try(var stream=getClass().getResourceAsStream("/assets/expertpvp/"+path)){
            assertNotNull(stream,path);var result=new HashMap<String,String>();
            JsonParser.parseReader(new InputStreamReader(stream,StandardCharsets.UTF_8)).getAsJsonObject().entrySet()
                .forEach(e->result.put(e.getKey(),e.getValue().getAsString()));return result;
        }
    }
    @Test void englishAndRussianHaveMatchingKeysAndNoRussianInEnglish()throws Exception{
        var en=resource("lang/en_us.json");var ru=resource("lang/ru_ru.json");assertEquals(en.keySet(),ru.keySet());
        en.forEach((key,value)->assertFalse(Pattern.compile("[\\u0400-\\u04ff]").matcher(value).find(),key));
        assertTrue(en.size()>750);
    }
    @Test void aliasesAlwaysResolveInBothLanguagesAndKeepFormatArguments()throws Exception{
        var en=resource("lang/en_us.json");var ru=resource("lang/ru_ru.json");var aliases=resource("ui-aliases.json");
        var format=Pattern.compile("%(?:\\d+\\$)?(?:\\.\\d+)?[sdif]");
        for(String key:new HashSet<>(aliases.values())){
            assertTrue(en.containsKey(key),key);assertTrue(ru.containsKey(key),key);
            assertEquals(format.matcher(ru.get(key)).results().map(m->m.group()).toList(),format.matcher(en.get(key)).results().map(m->m.group()).toList(),key);
        }
    }
    @Test void englishFallbackProvidesLabelsBeforeClientResourceReload(){
        assertEquals("Victory",dev.expertpvp.review.ReviewText.outcome(dev.expertpvp.analytics.AnalyticsModel.Outcome.WIN));
        assertEquals("Accuracy, estimated",dev.expertpvp.review.ReviewText.metric("estimated_accuracy_percent"));
        assertEquals("1.000 s",dev.expertpvp.review.ReviewText.time(1_000_000,0));
    }
    @Test void privateExportDisclosureNamesRetainedTelemetryAndExcludedFiles()throws Exception{
        String confirmation="expertpvp.ui.export_a_copy_without_names_server_details_and_text__d6875627",preview="expertpvp.ui.names_server_details_and_free_text_are_hidden_uuids__a6ae8339";
        var en=resource("lang/en_us.json");var ru=resource("lang/ru_ru.json");var aliases=resource("ui-aliases.json");
        for(String key:List.of(confirmation,preview)){assertTrue(en.get(key).contains("UUID"));assertTrue(en.get(key).contains("raw combat telemetry"));for(String field:List.of("ping","clicks","hits","damage","health","cooldowns","distance","timing"))assertTrue(en.get(key).contains(field));assertTrue(en.get(key).contains("note files"));assertTrue(ru.get(key).contains("UUID"));assertTrue(ru.get(key).contains("телеметр"));for(String field:List.of("пинг","клики","попадания","урон","здоровье","перезарядка","дистанция","время"))assertTrue(ru.get(key).contains(field));assertTrue(ru.get(key).contains("заметок"));assertEquals(key,aliases.get(en.get(key)));assertEquals(key,aliases.get(ru.get(key)));}
        assertEquals(confirmation,aliases.get("Export a copy without names, server details and text? UUIDs remain. Statistics and notes are excluded."));assertEquals(preview,aliases.get("Names, server details and free text are hidden. UUIDs remain linkable; summaries and notes are excluded."));
    }
    @Test void privateExportWarningsDiscloseResidualContentLinkability()throws Exception{
        var en=resource("lang/en_us.json");for(String key:List.of("expertpvp.ui.export_a_copy_without_names_server_details_and_text__d6875627","expertpvp.ui.names_server_details_and_free_text_are_hidden_uuids__a6ae8339")){String warning=en.get(key);assertTrue(warning.contains("Visible replay content"),key);assertTrue(warning.contains("UUIDs"),key);}
    }
    @Test void archivedEstimateMethodsCanBePresentedWithoutChangingArchiveText()throws Exception{
        var alias=resource("ui-aliases.json").keySet().stream().filter(s->s.startsWith("\u041e\u0446\u0435\u043d\u043a\u0430:")).findFirst().orElseThrow();
        String original=alias;assertTrue(UiText.localize(alias).startsWith("Estimate:"));assertEquals(original,alias);
    }
}
