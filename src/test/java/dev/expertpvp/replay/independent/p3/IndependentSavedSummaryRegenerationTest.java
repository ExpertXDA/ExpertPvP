package dev.expertpvp.replay.independent.p3;

import dev.expertpvp.analytics.*;
import dev.expertpvp.config.ConfigManager;
import dev.expertpvp.modules.MatchSummaryStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

/** Joint disk/codec/version regression. Literal thresholds yield1/2 then2/2; the source file is read-only. */
final class IndependentSavedSummaryRegenerationTest {
    @TempDir Path temporary;
    private static String sha(Path path)throws Exception{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)));}

    @Test void stat18_closedSavedSummaryReloadsThroughCodecAndRegeneratesNewVersionWithoutChangingSource()throws Exception{
        P3AnalyticsFixture fixture=new P3AnalyticsFixture();fixture.attack(100_000,false,.6,null);fixture.attack(200_000,false,.95,null);
        var original=fixture.finish(1_000_000);Path storeRoot=temporary.resolve("actual-summary-store");
        MatchSummaryStore.StoredSummary persisted;
        try(MatchSummaryStore writer=new MatchSummaryStore(storeRoot)){
            persisted=writer.persist(original).get(10,TimeUnit.SECONDS);
        } // The write channel and first store are closed before a separate store/codec reads the file.
        Path source=storeRoot.resolve(persisted.fileName());assertTrue(Files.isRegularFile(source));String before=sha(source);
        AnalyticsModel.MatchSummary loaded;
        try(MatchSummaryStore reader=new MatchSummaryStore(storeRoot)){
            loaded=reader.load(original.matchId()).get(10,TimeUnit.SECONDS);
        }
        assertNotSame(original,loaded);assertEquals(original.archive().events(),loaded.archive().events());
        assertEquals("expertpvp.metrics/1",loaded.metricVersion());
        assertEquals(.5,loaded.metrics().get("cooldown_ready_ratio").value());assertEquals(2,loaded.metrics().get("cooldown_ready_ratio").denominator());
        List<AnalyticsModel.ObservedEvent> primary=List.copyOf(loaded.archive().events());
        MetricDefinitions revised=new MetricDefinitions("expertpvp.metrics/2",.5,3_000_000,2_000_000,50,150,2);
        var regenerated=AnalyticsCollector.regenerate(loaded.archive(),revised);
        assertEquals("expertpvp.metrics/2",regenerated.metricVersion());assertEquals(1,regenerated.metrics().get("cooldown_ready_ratio").value());
        assertEquals(2,regenerated.metrics().get("cooldown_ready_ratio").denominator());assertEquals(primary,regenerated.archive().events());
        assertEquals(primary,loaded.archive().events());assertEquals("expertpvp.metrics/1",loaded.metricVersion());
        assertEquals(.5,loaded.metrics().get("cooldown_ready_ratio").value());assertEquals(before,sha(source));
        try(MatchSummaryStore reopened=new MatchSummaryStore(storeRoot)){
            var stillOriginal=reopened.load(original.matchId()).get(10,TimeUnit.SECONDS);
            assertEquals("expertpvp.metrics/1",stillOriginal.metricVersion());assertEquals(.5,stillOriginal.metrics().get("cooldown_ready_ratio").value());assertEquals(primary,stillOriginal.archive().events());
        }
        String after=sha(source);assertEquals(before,after);
        try(var files=Files.list(storeRoot)){assertEquals(List.of(persisted.fileName()),files.map(path->path.getFileName().toString()).toList());}
        Path output=Path.of(System.getProperty("expertpvp.independentP3Out","build/test-evidence/p3-independent"));Files.createDirectories(output);
        Files.copy(source,output.resolve("saved-summary-v1.combat.json"),StandardCopyOption.REPLACE_EXISTING);
        Map<String,Object> proof=new LinkedHashMap<>();proof.put("caseId","STAT-18");proof.put("scope","actual saved summary; writer/store closed; fresh store codec reload; explicit new formula; source immutability");
        proof.put("sourceFile",persisted.fileName());proof.put("sourceBytes",Files.size(source));proof.put("sha256BeforeReload",before);proof.put("sha256AfterVersion2RegenerationAndSecondReload",after);
        proof.put("sourceMetricVersion",loaded.metricVersion());proof.put("regeneratedMetricVersion",regenerated.metricVersion());proof.put("literalSourceCooldownRatio",.5);proof.put("literalRegeneratedCooldownRatio",1.0);proof.put("literalDenominator",2);
        proof.put("sourceEventSequences",primary.stream().map(event->event.stamp().eventSeq()).toList());proof.put("unchangedPrimaryEvents",primary.equals(regenerated.archive().events()));
        proof.put("oracleProvenance","Literal arithmetic from frozen metric thresholds; author previously reviewed own production APIs, so this is not a source-unaware authorship claim");
        Files.writeString(output.resolve("saved-summary-regeneration.json"),ConfigManager.JSON.toJson(proof));
    }
}
