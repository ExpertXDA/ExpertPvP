package dev.expertpvp.modules;

import dev.expertpvp.analytics.AnalyticsModel.*;
import dev.expertpvp.replay.capture.*;
import dev.expertpvp.replay.model.EprjModel;
import dev.expertpvp.replay.storage.*;
import dev.expertpvp.timeline.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

final class ReplayObservationTranslatorTest {
    @TempDir Path directory;
    private static final UUID SELF=UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final String META="{\"gameVersion\":\"1.21.11\",\"modVersion\":\"0.3.0-alpha.1\",\"formatFeatures\":[\"payload-schema-1\"],\"dictionaryVersion\":1,\"capturePolicy\":\"CLIENT_OBSERVED_BOUNDED\",\"privacyFlags\":{\"recordChat\":false,\"recordTokens\":false,\"recordHiddenInventories\":false,\"uploadTelemetry\":false}}";
    private static ObservedEvent observed(TimelineStamp stamp,Observation value){return new ObservedEvent(stamp,1L,value,Quality.OBSERVED,Provenance.SERVER_OBSERVED,"test.server");}
    @Test void totemAtZeroClientHealthStaysResurrectionInBothDomainsAndFrozenWire()throws Exception{
        MatchTimeline timeline=new MatchTimeline(()->0);Path target=directory.resolve("totem.eprj");
        try(var capture=new CaptureCoordinator(CaptureSettings.DEFAULT,()->0,FrameSink.JOURNAL,null,timeline)){
            capture.start(new StartRequest(target,new EprjModel.Header(UUID.randomUUID(),0,774,1),new EprjModel.Meta(META),new EpochSpec("minecraft:overworld",0,64,0,EprjModel.Reason.MANUAL,1L))).get(5,TimeUnit.SECONDS);
            capture.beginTick(1);TimelineStamp shared=timeline.next(1);
            var raw=observed(shared,new SelfLife(false,true));
            var wire=(EprjModel.CombatEvent)ReplayObservationTranslator.observation(raw,SELF,id->null,1).orElseThrow();
            assertEquals(EprjModel.CombatType.TOTEM_OBSERVED,wire.type());assertEquals(shared.eventSeq(),wire.sourceEventSeq());
            assertTrue(capture.emitStamped(shared,wire));capture.endTick();assertEquals(CaptureStatus.READY,capture.finish(EprjModel.Reason.MANUAL).get(5,TimeUnit.SECONDS).status());
            try(var reader=new EprjJournalReader(target,EprjLimits.DEFAULT)){
                List<EprjModel.TimedEvent> resurrection=new ArrayList<>();reader.visitFrames((ordinal,meta,frame)->{if(frame.payload() instanceof EprjModel.EventBatch batch)for(var event:batch.events())if(event.event() instanceof EprjModel.CombatEvent)resurrection.add(event);});
                assertEquals(1,resurrection.size());assertEquals(new EprjModel.Stamp(shared.timeUs(),shared.eventSeq(),shared.clientTickSeq()),resurrection.getFirst().stamp());
                assertEquals(EprjModel.CombatType.TOTEM_OBSERVED,((EprjModel.CombatEvent)resurrection.getFirst().event()).type());
            }
        }
    }
    @Test void nativeUnknownDamageHasNoInventedAmountOrTargetTrack(){
        var wire=(EprjModel.CombatEvent)ReplayObservationTranslator.observation(observed(new TimelineStamp(0,1,0),new DamageObserved(null,SELF,null)),SELF,id->null,1).orElseThrow();
        assertNull(wire.damageAmount());assertNull(wire.actor());assertNull(wire.target());assertEquals(EprjModel.CombatType.DAMAGE_EVENT_OBSERVED,wire.type());
    }
    @Test void underflowOrOverflowCannotSilentlyBecomeZeroHpOrInfiniteCooldown(){
        assertThrows(IllegalArgumentException.class,()->ReplayObservationTranslator.observation(observed(new TimelineStamp(0,1,0),new SelfHealth(0,1e-300,0)),SELF,id->null,1));
        assertThrows(IllegalArgumentException.class,()->ReplayObservationTranslator.observation(observed(new TimelineStamp(0,1,0),new SelfHealth(1e300,1e300,0)),SELF,id->null,1));
    }
    @Test void guiClickHasNoRecordingCombatEvent(){assertTrue(ReplayObservationTranslator.observation(observed(new TimelineStamp(0,1,0),new PhysicalClick(Button.LEFT,false)),SELF,id->null,1).isEmpty());}
}
