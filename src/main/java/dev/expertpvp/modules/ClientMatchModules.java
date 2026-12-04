package dev.expertpvp.modules;

import com.google.gson.JsonObject;
import dev.expertpvp.analytics.platform.NativeCombatObserver;
import dev.expertpvp.core.ExpertPvPClient;
import dev.expertpvp.replay.capture.*;
import dev.expertpvp.replay.capture.platform.ClientCaptureAdapter;
import dev.expertpvp.replay.model.EprjModel;
import dev.expertpvp.replay.storage.ByteBudget;
import net.minecraft.client.Minecraft;
import java.util.*;

/** Official native read-only adapters, instantiated only by the explicit consumer opt-ins. */
public final class ClientMatchModules {
    private ClientMatchModules(){}
    public static MatchModuleCoordinator create(ExpertPvPClient app){
        Minecraft mc=Minecraft.getInstance();var root=mc.gameDirectory.toPath().resolve("expertpvp");
        ByteBudget budget=app.replayBudget();
        ReplayRecordingController recorder=new ReplayRecordingController(root.resolve("replays/temp"),(capture,settings,participants)->{
            ClientCaptureAdapter nativeCapture=new ClientCaptureAdapter(mc,capture,settings,false);
            return new ReplayRecordingController.Driver(){
                public void start(){nativeCapture.start();}public void tick(){nativeCapture.tick();}
                public Optional<EprjModel.TrackRef> capturedTrack(UUID id){return nativeCapture.capturedTrack(id);}
                public void setParticipants(Set<UUID> ids){nativeCapture.setParticipants(ids);}
                public void close(){nativeCapture.close();}
            };
        },app.recordingStorage().frameFactory(),budget);
        var environment=new MatchModuleCoordinator.Environment(){
            public UUID selfId(){return mc.player==null?null:mc.player.getUUID();}
            public boolean captureAvailable(){return mc.level!=null&&mc.player!=null&&dev.expertpvp.screens.ReplayPlayerScreen.captureMayStart();}
            public EpochSpec epoch(EprjModel.Reason reason,Long roundId){return ClientCaptureAdapter.epochSpec(mc,reason,roundId);}
            public EprjModel.Meta metadata(UUID matchId){
                JsonObject value=new JsonObject();value.addProperty("gameVersion","1.21.11");value.addProperty("modVersion",ExpertPvPClient.version());
                var features=new com.google.gson.JsonArray();features.add("payload-schema-1");value.add("formatFeatures",features);
                value.addProperty("dictionaryVersion",1);value.addProperty("capturePolicy","CLIENT_OBSERVED_BOUNDED");
                JsonObject privacy=new JsonObject();privacy.addProperty("recordChat",false);privacy.addProperty("recordTokens",false);privacy.addProperty("recordHiddenInventories",false);privacy.addProperty("uploadTelemetry",false);value.add("privacyFlags",privacy);
                return new EprjModel.Meta(value.toString());
            }
        };
        return new MatchModuleCoordinator(app.duels().lifecycle(),app.moduleSettings().get(),environment,callback->{
            NativeCombatObserver nativeObserver=new NativeCombatObserver(mc,callback,app.duels().lifecycle()::participants);
            return new MatchModuleCoordinator.Observer(){
                public void start(){nativeObserver.start();}public void tick(){nativeObserver.tick();}
                public void requestOwnSnapshot(){nativeObserver.requestOwnSnapshot();}
                public boolean active(){return nativeObserver.active();}
                public long ownHealthReads(){return nativeObserver.diagnostics().ownHealthReads();}
                public void close(){nativeObserver.close();}
            };
        },recorder,new MatchSummaryStore(root.resolve("combat")),budget,ExpertPvPClient.LOGGER::warn,app.recordingStorage());
    }
}
