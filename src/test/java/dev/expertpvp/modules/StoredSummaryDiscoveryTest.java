package dev.expertpvp.modules;

import dev.expertpvp.replay.storage.ByteBudget;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class StoredSummaryDiscoveryTest {
    @TempDir Path temp;
    private static final UUID SELF=new UUID(0,2);
    private static String literal(UUID source){return "{\"schema\":1,\"summary\":[\""+source+"\",\""+SELF+"\",[0,1,0],[100,2,1],\"UNKNOWN\",\"MANUAL\",\"literal.metrics/1\",true,{},[],[],[\""+source+"\",\""+SELF+"\",[0,1,0],[[\"expertpvp.metrics/1\",0.9,3000000,2000000,50,150,2],64,true,[]],[],[100,2,1],\"UNKNOWN\",\"MANUAL\",null]]}";}
    @Test void explicitGlobalDiscoveryPagesAfterRestartWithoutRecordingCatalogOrArchiveCache()throws Exception{
        Path directory=Files.createDirectory(temp.resolve("combat"));var expected=new TreeSet<UUID>();
        for(int i=100;i<175;i++){UUID id=new UUID(0,i);String content=literal(id);if(i==131)content=content.replace("\"schema\":1","\"schema\":2");else expected.add(id);Files.writeString(directory.resolve(id+".combat.json"),content);}
        Files.writeString(directory.resolve("foreign.combat.json"),"Do not parse");Files.writeString(directory.resolve("README.txt"),"Keep me");Files.createDirectory(directory.resolve(new UUID(0,199)+".combat.json"));
        var budget=new ByteBudget(96L*1024*1024);var found=new TreeSet<UUID>();UUID after;
        try(var store=new MatchSummaryStore(directory)){assertFalse(store.diagnostics().workerStarted());try(var page=store.discoverPage(null,budget,()->false).get(10,TimeUnit.SECONDS)){assertEquals(63,page.entries().size());assertTrue(page.hasMore());assertEquals(1,page.invalidFiles());assertEquals(3,page.ignoredFiles());assertEquals(new UUID(0,163),page.after());page.entries().forEach(entry->{assertEquals(entry.matchId()+".combat.json",entry.fileName());assertEquals("literal.metrics/1",entry.metricVersion());assertEquals(0,entry.rounds());assertEquals(0,entry.moments());assertTrue(entry.partial());found.add(entry.matchId());});after=page.after();assertEquals(128L*1024,budget.used());}assertEquals(0,budget.used());}
        try(var restarted=new MatchSummaryStore(directory);var page=restarted.discoverPage(after,budget,()->false).get(10,TimeUnit.SECONDS)){assertFalse(page.hasMore());assertEquals(11,page.entries().size());assertEquals(0,page.invalidFiles());page.entries().forEach(entry->found.add(entry.matchId()));}assertEquals(expected,found);assertEquals(0,budget.used());assertEquals("Do not parse",Files.readString(directory.resolve("foreign.combat.json")));assertEquals("Keep me",Files.readString(directory.resolve("README.txt")));assertTrue(Files.readString(directory.resolve(new UUID(0,131)+".combat.json")).contains("\"schema\":2"));
    }
    @Test void globalAndNamespacedProjectionUseSameStatsWorkerAndExpectedSourceLeaf()throws Exception{
        UUID source=new UUID(0,100);Path global=Files.createDirectory(temp.resolve("global")),namespace=Files.createDirectory(temp.resolve("import-view"));Files.writeString(global.resolve(source+".combat.json"),literal(source));Path imported=namespace.resolve(source+".combat.json");Files.writeString(imported,literal(source));var budget=new ByteBudget(96L*1024*1024);
        try(var store=new MatchSummaryStore(global)){try(var a=store.loadProjection(source,budget,()->false).get(10,TimeUnit.SECONDS);var b=store.loadProjection(imported,source,budget,()->false).get(10,TimeUnit.SECONDS)){assertEquals(a.view(),b.view());assertEquals(a.sha256(),b.sha256());assertTrue(store.diagnostics().workerStarted());assertEquals(1,store.diagnostics().workerThreads());assertEquals(2,store.diagnostics().completed());}assertEquals(0,budget.used());assertThrows(ExecutionException.class,()->store.loadProjection(imported,new UUID(0,101),budget,()->false).get(10,TimeUnit.SECONDS));assertEquals(0,budget.used());}
    }
    @Test void missingDirectoryCancellationAndMemoryFailureCreateNoDirectoryOrSyntheticSummary()throws Exception{
        Path missing=temp.resolve("absent");var budget=new ByteBudget(96L*1024*1024);try(var store=new MatchSummaryStore(missing)){assertFalse(Files.exists(missing));assertFalse(store.diagnostics().workerStarted());try(var page=store.discoverPage(null,budget,()->false).get(10,TimeUnit.SECONDS)){assertTrue(page.entries().isEmpty());assertFalse(page.hasMore());assertNull(page.after());}assertFalse(Files.exists(missing));assertEquals(0,budget.used());assertThrows(ExecutionException.class,()->store.discoverPage(null,budget,()->true).get(10,TimeUnit.SECONDS));assertEquals(0,budget.used());var small=new ByteBudget(1024);assertThrows(ExecutionException.class,()->store.discoverPage(null,small,()->false).get(10,TimeUnit.SECONDS));assertEquals(0,small.used());assertFalse(Files.exists(missing));}
    }
}
