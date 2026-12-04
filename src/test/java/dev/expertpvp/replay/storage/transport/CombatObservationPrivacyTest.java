package dev.expertpvp.replay.storage.transport;

import com.google.gson.*;
import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.storage.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import static dev.expertpvp.replay.storage.transport.TransportModel.*;
import static org.junit.jupiter.api.Assertions.*;

class CombatObservationPrivacyTest {
    @TempDir Path temp;
    private static final String ID="11111111-1111-4111-8111-111111111111";
    private static String literal(String kind,String body){return "{\"schema\":1,\"sourceId\":\"http://127.0.0.1:9/private-auth-canary\",\"quality\":\"OBSERVED\",\"provenance\":\"SERVER_OBSERVED\",\"kind\":\""+kind+"\","+body+"}";}
    private static VisualAttachment attachment(String text){return new VisualAttachment(CombatObservationPrivacy.KEY,1,new OpaqueVisual(new Bytes(text.getBytes(StandardCharsets.UTF_8))));}
    private static String text(VisualAttachment value){return new String(((OpaqueVisual)value.data()).bytes().array(),StandardCharsets.UTF_8);}
    private static List<String> vectors(){return List.of(
        literal("PHYSICAL_CLICK","\"button\":\"LEFT\",\"gameplay\":true"),literal("PING_SAMPLE","\"milliseconds\":2147483647"),
        literal("HIT_EVIDENCE","\"attemptEventSeq\":9223372036854775807,\"actor\":null,\"target\":\""+ID+"\",\"outcome\":\"PROBABLE\",\"damage\":2.75,\"critical\":null"),
        literal("CRITICAL_OBSERVED","\"actor\":\""+ID+"\",\"target\":null,\"confirmed\":false"),literal("SPATIAL_BOUNDARY","\"entity\":null"),
        literal("SELF_LIFE","\"alive\":false,\"resurrection\":true"),literal("ANALYTICS_COVERAGE_GAP","\"reason\":\"secret gap text\""),
        literal("ANALYTICS_COLLECTION_STATE","\"enabled\":false,\"roundId\":7,\"actualRoundStartUs\":9223372036854775807"),
        literal("ANALYTICS_BOUNDARY","\"boundary\":\"LEVEL_CHANGE\",\"outcome\":\"UNKNOWN\",\"reason\":\"secret boundary text\""));}
    @Test void participantLatencyRetainsTimingValueAndPseudonymousIdentityWithoutNames()throws Exception{
        String raw=literal("PARTICIPANT_PING","\"participant\":\""+ID+"\",\"milliseconds\":180");
        var redacted=CombatObservationPrivacy.redact(attachment(raw));
        assertEquals(redacted,CombatObservationPrivacy.redact(redacted));
        var fields=JsonParser.parseString(text(redacted)).getAsJsonObject();
        assertEquals(ID,fields.get("participant").getAsString());
        assertEquals(180,fields.get("milliseconds").getAsInt());
        assertFalse(fields.has("name"));assertEquals("hidden",fields.get("sourceId").getAsString());
    }
    @Test void allNineClosedKindsRedactOnlyFreeTextAndPreserveNumbersIdsNullsAndContext()throws Exception{
        for(String original:vectors()){var before=attachment(original);byte[] unchanged=((OpaqueVisual)before.data()).bytes().array();var result=CombatObservationPrivacy.redact(before);var expected=JsonParser.parseString(original).getAsJsonObject();expected.addProperty("sourceId","hidden");if(expected.has("reason"))expected.addProperty("reason","hidden");var actual=JsonParser.parseString(text(result)).getAsJsonObject();assertEquals(expected,actual);for(var field:expected.entrySet())if(field.getValue().isJsonPrimitive()&&field.getValue().getAsJsonPrimitive().isNumber())assertEquals(0,new java.math.BigDecimal(field.getValue().getAsString()).compareTo(new java.math.BigDecimal(actual.get(field.getKey()).getAsString())),field.getKey());assertEquals(result,CombatObservationPrivacy.redact(result));assertArrayEquals(unchanged,((OpaqueVisual)before.data()).bytes().array());assertFalse(text(result).contains("private-auth-canary"));assertFalse(text(result).contains("secret "));}
        var emptyContext=attachment(literal("ANALYTICS_COLLECTION_STATE","\"enabled\":true,\"roundId\":null,\"actualRoundStartUs\":null"));assertTrue(text(CombatObservationPrivacy.redact(emptyContext)).contains("\"roundId\":null"));
        var unknownHit=attachment(literal("HIT_EVIDENCE","\"attemptEventSeq\":null,\"actor\":null,\"target\":null,\"outcome\":\"CONFIRMED\",\"damage\":null,\"critical\":false"));assertTrue(text(CombatObservationPrivacy.redact(unknownHit)).contains("\"damage\":null"));
    }
    @Test void unknownDuplicateMissingWrongTypeEnumRangeUtf8AndOversizeRefuseWithTypedCode()throws Exception{
        String valid=vectors().get(0),hit=vectors().get(2),collection=vectors().get(7);
        for(String bad:List.of(valid.replace("\"schema\":1","\"schema\":2"),valid.replace("\"schema\":1","\"schema\":1.0"),valid.replace("\"schema\":1","\"schema\":1e0"),valid.replace("PHYSICAL_CLICK","FUTURE_KIND"),valid.replace("\"OBSERVED\"","\"FUTURE\""),valid.replace("\"SERVER_OBSERVED\"","\"FUTURE\""),valid.replace("\"gameplay\":true","\"gameplay\":\"true\""),valid.replace("\"button\":\"LEFT\"","\"button\":[]"),valid.replace("\"button\":\"LEFT\",",""),valid.replace("\"gameplay\":true","\"gameplay\":true,\"extra\":1"),valid.replace("\"schema\":1","\"schema\":1,\"schema\":1"),valid+"{}",hit.replace("2.75","1e999"),hit.replace("2.75","-1"),hit.replace("2.75","1e-999"),hit.replace("9223372036854775807","9223372036854775808"),hit.replace(ID,"1-1-1-1-1"),collection.replace("\"roundId\":7","\"roundId\":0"),collection.replace("\"roundId\":7","\"roundId\":null"),vectors().get(1).replace("2147483647","2147483648"),valid.replace("private-auth-canary","x".repeat(300)))){
            var failure=assertThrows(EprjException.class,()->CombatObservationPrivacy.redact(attachment(bad)),bad);assertEquals("PRIVACY_UNSUPPORTED",failure.code());
        }
        for(VisualAttachment bad:List.of(new VisualAttachment(CombatObservationPrivacy.KEY,2,new OpaqueVisual(new Bytes(valid.getBytes(StandardCharsets.UTF_8)))),new VisualAttachment(CombatObservationPrivacy.KEY,1,new OpaqueVisual(new Bytes(new byte[]{(byte)0xc0,(byte)0x80}))),new VisualAttachment(CombatObservationPrivacy.KEY,1,new OpaqueVisual(new Bytes(new byte[16385]))))){assertEquals("PRIVACY_UNSUPPORTED",assertThrows(EprjException.class,()->CombatObservationPrivacy.redact(bad)).code());}
    }
    @Test void signedZeroAndExponentLexemesKeepExactDoubleBitsAndLongIds()throws Exception{
        for(String number:List.of("-0.0","1.25e+3","4.9e-324")){
            String original=literal("HIT_EVIDENCE","\"attemptEventSeq\":9223372036854775807,\"actor\":null,\"target\":null,\"outcome\":\"PROBABLE\",\"damage\":"+number+",\"critical\":null");
            var sanitized=CombatObservationPrivacy.redact(attachment(original));String encoded=text(sanitized);var actual=JsonParser.parseString(encoded).getAsJsonObject();
            assertEquals(Long.MAX_VALUE,actual.get("attemptEventSeq").getAsLong());assertEquals(Double.doubleToRawLongBits(Double.parseDouble(number)),Double.doubleToRawLongBits(actual.get("damage").getAsDouble()));assertTrue(encoded.contains("\"damage\":"+number),"Validated numeric token must survive unchanged: "+number);assertEquals(sanitized,CombatObservationPrivacy.redact(sanitized));assertTrue(actual.get("actor").isJsonNull());
        }
        assertEquals("PRIVACY_UNSUPPORTED",assertThrows(EprjException.class,()->CombatObservationPrivacy.redact(attachment(vectors().get(2).replace("2.75","-1e-999")))).code());
    }
    @Test void eventCheckpointAndSectionPageAttachmentsAreRewrittenAndDigestsRemainValid()throws Exception{
        UUID recording=UUID.randomUUID();var event=attachment(vectors().get(7));var pageAttachment=attachment(vectors().get(6));Path original=journal(recording,event,pageAttachment,false);byte[] before=Files.readAllBytes(original);var budget=new ByteBudget(96L*1024*1024);Path bundle=temp.resolve("private.eprb");var transport=new ReplayTransport(TransportLimits.DEFAULT,budget);transport.exportBundle(TransportFixture.bundle(original,recording),bundle,Privacy.HIDE_NAMES_HOST_TEXT,temp.resolve("private-work"),Cancellation.NONE);
        try(var imported=transport.stageImport(bundle,temp.resolve("imported"),UUID::randomUUID,Cancellation.NONE);var reader=new EprjJournalReader(imported.journals().getFirst().path(),EprjLimits.DEFAULT)){
            boolean sawEvent=false,sawCheckpoint=false,sawPage=false;
            for(int i=0;i<reader.frameCount();i++)try(var lease=reader.leaseFrame(i)){Frame frame=lease.frame();if(frame.payload() instanceof SectionPages pages){var page=pages.pages().getFirst();EprjWire.verifyPage(page);assertEquals(CombatObservationPrivacy.redact(pageAttachment),page.attachments().getFirst());sawPage=true;}
                if(frame.payload() instanceof EventBatch batch)for(var timed:batch.events())if(timed.event() instanceof VisualEvent v){assertEquals(new Stamp(20,3,2),timed.stamp());assertEquals(1L,v.epochId());assertEquals(CombatObservationPrivacy.redact(event),v.attachment());sawEvent=true;}
                if(frame.payload() instanceof Checkpoint cp){assertEquals(new Stamp(30,3,2),cp.stamp());assertEquals(CombatObservationPrivacy.redact(event),cp.activeVisuals().getFirst().attachment());sawCheckpoint=true;}}
            assertTrue(sawEvent&&sawCheckpoint&&sawPage);assertEquals(EprjJournalReader.Status.READY,reader.status());
        }assertArrayEquals(before,Files.readAllBytes(original));assertEquals(0,budget.used());
    }
    @Test void privateClaimsRequireCanonicalRedactedObservationAndUnknownAdapterIsTypedUnsupported()throws Exception{
        UUID recording=UUID.randomUUID();var raw=attachment(vectors().get(6));Path bad=journal(recording,raw,raw,true);var budget=new ByteBudget(96L*1024*1024);var limits=TransportLimits.DEFAULT;var failure=assertThrows(EprjException.class,()->PrivacyRewriter.verifyPrivate(new JournalOps.Source(bad,0,Files.size(bad),JournalMode.COMPLETE,null),limits,budget,Cancellation.NONE));assertEquals("PRIVACY_CLAIM",failure.code());
        var redacted=CombatObservationPrivacy.redact(raw);Path good=journal(UUID.randomUUID(),redacted,redacted,true);PrivacyRewriter.verifyPrivate(new JournalOps.Source(good,0,Files.size(good),JournalMode.COMPLETE,null),limits,budget,Cancellation.NONE);
        Path unknown=TransportFixture.journal(temp.resolve("unknown"),UUID.randomUUID(),false,new VisualAttachment("expertpvp:unknown_private",1,new OpaqueVisual(new Bytes(new byte[]{1}))),774);var unsupported=assertThrows(EprjException.class,()->PrivacyRewriter.preflight(new JournalOps.Source(unknown,0,Files.size(unknown),JournalMode.COMPLETE,null),limits,budget,Cancellation.NONE));assertEquals("PRIVACY_UNSUPPORTED",unsupported.code());assertEquals(0,budget.used());
    }
    private Path journal(UUID recording,VisualAttachment event,VisualAttachment pageAttachment,boolean privateMeta)throws Exception{
        Path dir=Files.createDirectory(temp.resolve(recording.toString())),path=dir.resolve(recording+".eprj");var epoch=new EpochBegin(1,"minecraft:overworld",0,0,0,Reason.MANUAL,null);var boundary=new MatchRoundEvent(MatchSignal.MATCH_START,TransportFixture.SOURCE,null,1L,privateMeta?"hidden":"private.profile",1,privateMeta?"hidden":"private.rule",SignalSource.SYSTEM,.8f,List.of(),Outcome.UNKNOWN,Reason.MATCH_START);var visual=new VisualEvent(VisualScope.EPOCH,null,null,1L,event);
        var page=EprjWire.pageWithDigest(new SectionPage(1,List.of(),0,Bytes.EMPTY,KnownMaskMode.EMPTY,Bytes.EMPTY,Bytes.EMPTY,Bytes.EMPTY,null,List.of(pageAttachment),new Bytes(new byte[32])));
        var meta=JsonParser.parseString(TransportFixture.META).getAsJsonObject();if(privateMeta){meta.remove("host");meta.remove("serverProfileId");meta.getAsJsonObject("privacyFlags").addProperty("anonymized",true);}
        try(var writer=new EprjJournalWriter(path,new Header(recording,1,774,1),EprjLimits.DEFAULT)){
            writer.append(new Frame(0,0,FrameType.META,true,new Meta(meta.toString())));writer.append(new Frame(1,0,FrameType.EPOCH_BEGIN,true,new EventBatch(FrameType.EPOCH_BEGIN,List.of(new TimedEvent(new Stamp(0,1,0),epoch)))));writer.append(new Frame(2,0,FrameType.SECTION_PAGE,true,new SectionPages(List.of(page))));writer.append(new Frame(3,10,FrameType.MATCH_ROUND_EVENTS,true,new EventBatch(FrameType.MATCH_ROUND_EVENTS,List.of(new TimedEvent(new Stamp(10,2,1),boundary)))));writer.append(new Frame(4,20,FrameType.VISUAL_EVENTS,false,new EventBatch(FrameType.VISUAL_EVENTS,List.of(new TimedEvent(new Stamp(20,3,2),visual)))));writer.append(new Frame(5,30,FrameType.CHECKPOINT,true,new Checkpoint(new Stamp(30,3,2),epoch,null,List.of(),List.of(),List.of(boundary),List.of(visual),List.of())));writer.commit(Reason.MANUAL);
        }return path;
    }
}
