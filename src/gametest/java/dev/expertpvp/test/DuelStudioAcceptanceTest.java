package dev.expertpvp.test;

import dev.expertpvp.config.*;
import dev.expertpvp.core.ExpertPvPClient;
import dev.expertpvp.duel.*;
import dev.expertpvp.screens.*;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.gui.components.*;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.sounds.SoundSource;
import org.lwjgl.glfw.GLFW;
import java.nio.file.*;
import java.util.*;
import static dev.expertpvp.duel.DuelEvent.*;

/** Actual isolated Minecraft networking/rendering/UI; the duel messages are controlled test fixtures. */
public final class DuelStudioAcceptanceTest implements FabricClientGameTest {
    private final Path out=Path.of(System.getProperty("expertpvp.evidence","evidence")).resolve("duel-studio");
    private final Map<String,Object> results=new LinkedHashMap<>();
    private static void check(boolean value,String message){if(!value)throw new AssertionError(message);}
    private void save(){try{Files.createDirectories(out);Files.writeString(out.resolve("results.json"),ConfigManager.JSON.toJson(results));}catch(Exception ex){throw new RuntimeException(ex);}}
    private void pass(String key,String value){results.put(key,"PASS: "+value);save();}
    private void shot(ClientGameTestContext ctx,String name){
        Path source=ctx.takeScreenshot("duel-"+name);
        try{Files.createDirectories(out);Files.copy(source,out.resolve(name+".png"),StandardCopyOption.REPLACE_EXISTING);}
        catch(Exception ex){throw new RuntimeException(ex);}
    }
    private static String tr(String key,Object...args){return I18n.get("expertpvp."+key,args);}
    private static void click(ClientGameTestContext ctx,String label){
        ctx.runOnClient(mc->{
            for(int i=0;i<40;i++){
                var target=mc.screen.children().stream().filter(c->c instanceof Button b&&b.getMessage().getString().equals(label)).findFirst().orElse(null);
                if(target instanceof Button b&&!b.visible)mc.screen.mouseScrolled(b.getX()+1,100,0,b.getY()<62?1:-1);else break;
            }
            for(var child:mc.screen.children())if(child instanceof Button b&&b.active&&b.visible&&b.getMessage().getString().equals(label)){
                b.onPress(new MouseButtonInfo(0,0));return;
            }
            throw new AssertionError("No visible button: "+label);
        });ctx.waitTicks(2);
    }
    @Override public void runTest(ClientGameTestContext ctx){
        var app=ExpertPvPClient.instance();var original=DuelWorkspace.copy(app.duelWorkspace().config());var hud=ConfigManager.copy(app.config().get());
        try{
            ctx.runOnClient(mc->{
                mc.getWindow().setWindowed(1280,720);mc.options.guiScale().set(2);mc.resizeDisplay();
                mc.getLanguageManager().setSelected("en_us");mc.options.languageCode="en_us";mc.reloadResourcePacks();
            });
            ctx.waitFor(mc->mc.getOverlay()==null&&I18n.get("expertpvp.apply").equals("Apply"),400);
            try(var world=ctx.worldBuilder().create()){
                world.getClientWorld().waitForChunksRender();ctx.waitTicks(8);
                ctx.getInput().pressKey(GLFW.GLFW_KEY_F8);ctx.waitTicks(2);
                check(ctx.computeOnClient(mc->mc.screen==null),"F8 no longer opens ExpertPvP editor");
                ctx.getInput().pressKey(GLFW.GLFW_KEY_F6);ctx.waitTicks(2);
                check(ctx.computeOnClient(mc->mc.screen instanceof SettingsScreen),"F6 opens settings");ctx.setScreen(()->null);
                ctx.getInput().pressKey(GLFW.GLFW_KEY_F7);ctx.waitTicks(2);
                check(ctx.computeOnClient(mc->mc.screen instanceof HudEditorScreen),"F7 opens HUD editor");ctx.setScreen(()->null);
                pass("UI-HOTKEYS","F6 settings and F7 editor work in real client; F8 no longer opens ExpertPvP");
                ctx.runOnClient(mc->app.openSettings());ctx.waitTicks(3);click(ctx,tr("section.performance"));ctx.waitTicks(3);
                check(ctx.computeOnClient(mc->mc.screen.children().stream().noneMatch(w->w instanceof Button b&&b.getMessage().getString().contains("Format error"))),"Performance controls contain no formatting errors");
                shot(ctx,"smooth-controls");ctx.setScreen(()->null);
                var early=DuelProfiles.defaults(new ClientConfig());var earlyProfile=early.servers.getFirst();
                earlyProfile.addresses=new ArrayList<>(List.of("singleplayer"));earlyProfile.notification.sound=false;
                ctx.runOnClient(mc->{
                    try{app.applyDuelProfiles(early);}catch(Exception ex){throw new RuntimeException(ex);}
                    app.duels().connect("singleplayer",mc.player.getName().getString());
                });
                int readyBefore=app.notifications().triggered();
                world.getServer().runOnServer(server->server.getPlayerList().getPlayers().getFirst().sendSystemMessage(
                        Component.literal("You can use \"/leave\" to leave the game.\nYou have 10 seconds to leave before statistics are counted.")));
                ctx.waitFor(mc->app.notifications().triggered()==readyBefore+1);
                check(ctx.computeOnClient(mc->app.duels().machine().state()==DuelStateMachine.State.PREPARING),"Signal fires during preparation, before combat");
                world.getServer().runOnServer(server->{var player=server.getPlayerList().getPlayers().getFirst();
                    player.sendSystemMessage(Component.literal("Game is starting in 3 seconds."));
                    player.sendSystemMessage(Component.literal("Round 1 has started."));
                    player.sendSystemMessage(Component.literal("Round 1 has started."));
                });ctx.waitFor(mc->app.duels().machine().state()==DuelStateMachine.State.ACTIVE);
                check(app.notifications().triggered()==readyBefore+1,"First round and countdown do not repeat the early signal");
                world.getServer().runOnServer(server->server.getPlayerList().getPlayers().getFirst().sendSystemMessage(Component.literal("You can use \"/leave\" to leave the game.")));
                ctx.waitFor(mc->app.notifications().triggered()==readyBefore+2);
                check(ctx.computeOnClient(mc->app.duels().machine().state()==DuelStateMachine.State.PREPARING),"Next duel is accepted despite missing previous end");
                world.getServer().runOnServer(server->server.getPlayerList().getPlayers().getFirst().sendSystemMessage(Component.literal("You can use \"/leave\" to leave the game.")));
                ctx.waitTicks(2);check(app.notifications().triggered()==readyBefore+2,"Repeated preparation is still deduplicated");
                pass("DUEL-CONSECUTIVE","A second duel notifies without an end message from the previous duel; duplicate preparation remains suppressed");
                pass("DUEL-EARLY-ACCEPTANCE","User screenshot preparation text reached real handler and notified before Round 1; countdown and first-round duplicates suppressed");
                ctx.runOnClient(mc->{
                    for(var tone:ClientConfig.Sound.values())if(tone.ordinal()>=ClientConfig.Sound.SOFT_PING.ordinal()){
                        var id=net.minecraft.resources.Identifier.fromNamespaceAndPath("expertpvp","duel."+tone.name().toLowerCase(Locale.ROOT));
                        check(mc.getSoundManager().getSoundEvent(id)!=null,"Custom sound event loaded: "+id);
                        var resource=net.minecraft.resources.Identifier.fromNamespaceAndPath("expertpvp","sounds/duel/"+tone.name().toLowerCase(Locale.ROOT)+".ogg");
                        check(mc.getResourceManager().getResource(resource).isPresent(),"Packaged Ogg loaded: "+resource);
                    }
                    app.pulse().clear();
                });
                pass("DUEL-CUSTOM-SOUNDS","All eight ExpertSound events and Ogg resources resolved through Minecraft resource manager; physical listening not claimed");
                var profile=new ServerDuelProfile();profile.id="qa-duel-studio";profile.name="QA server";profile.addresses.add("singleplayer");
                profile.sequence=ServerDuelProfile.Sequence.QUEUE_COUNTDOWN_START;profile.notification.sound=false;
                profile.rules.add(new ServerDuelProfile.Rule(Source.SYSTEM,Role.QUEUE,"{self} has joined the queue.",ServerDuelProfile.Match.TEMPLATE));
                profile.rules.add(new ServerDuelProfile.Rule(Source.TITLE,Role.COUNTDOWN,"Starting in {number} seconds.",ServerDuelProfile.Match.TEMPLATE));
                profile.rules.add(new ServerDuelProfile.Rule(Source.TITLE,Role.MATCH_START,"Fight!",ServerDuelProfile.Match.EXACT));
                profile.rules.add(new ServerDuelProfile.Rule(Source.SYSTEM,Role.MATCH_END,"won the game",ServerDuelProfile.Match.CONTAINS));
                var config=DuelWorkspace.copy(original);config.servers.removeIf(p->p.id.equals(profile.id));config.servers.add(profile);
                ctx.runOnClient(mc->{
                    try{app.applyDuelProfiles(config);}catch(Exception ex){throw new RuntimeException(ex);}
                    app.duels().connect("singleplayer",mc.player.getName().getString());app.openDuelStudio(null);
                    ((DuelStudioScreen)mc.screen).selectedProfile().rules.clear(); // An empty draft learns from the recording; live rules remain unchanged.
                });ctx.waitTicks(8);shot(ctx,"profiles-en");
                click(ctx,tr("sound")+": "+tr("duel.sound.chime"));
                ctx.runOnClient(mc->mc.screen.setFocused(mc.screen.children().stream().filter(w->w instanceof GlassDropdown<?> d&&d.isOpen()).findFirst().orElseThrow()));
                for(int i=0;i<ClientConfig.Sound.values().length-1;i++){ctx.getInput().pressKey(GLFW.GLFW_KEY_DOWN);ctx.waitTick();}
                shot(ctx,"sound-choice");ctx.getInput().pressKey(GLFW.GLFW_KEY_ENTER);ctx.waitTicks(2);
                check(ctx.computeOnClient(mc->((DuelStudioScreen)mc.screen).selectedProfile().notification.tone==ClientConfig.Sound.ROUND_FANFARE),"Last sound is reachable in the scrolling dropdown");
                click(ctx,tr("duel.sound.preview"));
                pass("DUEL-SOUND-CHOICE","Native keyboard selected the final combat preset in the scrolling list and used its separate preview button");
                click(ctx,tr("duel.record.start"));check(app.recorder().active(),"Record button starts capture and returns to gameplay");
                ctx.getInput().pressKey(GLFW.GLFW_KEY_F10);ctx.waitTicks(2);
                world.getServer().runOnServer(server->{var p=server.getPlayerList().getPlayers().getFirst();p.sendSystemMessage(Component.literal(p.getName().getString()+" has joined the queue."));});
                ctx.waitFor(mc->app.duels().machine().state()==DuelStateMachine.State.QUEUED);
                for(int n=3;n>0;n--){
                    int digit=n;
                    world.getServer().runOnServer(server->server.getPlayerList().getPlayers().getFirst().connection.send(new ClientboundSetTitleTextPacket(Component.literal("Starting in "+digit+" seconds."))));
                    ctx.waitTicks(3);
                }
                ctx.runOnClient(mc->mc.gui.clearTitles());ctx.waitTicks(2);shot(ctx,"pulse-base");
                int before=app.notifications().triggered();
                world.getServer().runOnServer(server->server.getPlayerList().getPlayers().getFirst().connection.send(new ClientboundSetTitleTextPacket(Component.literal("Fight!"))));
                ctx.waitFor(mc->app.notifications().triggered()==before+1);ctx.runOnClient(mc->mc.gui.clearTitles());
                long began=System.nanoTime();List<Long> frames=new ArrayList<>();
                for(int i=0;i<12;i++){
                    long target=began+i*55_000_000L;ctx.waitFor(mc->System.nanoTime()>=target,500);
                    frames.add((System.nanoTime()-began)/1_000_000);shot(ctx,String.format(Locale.ROOT,"pulse-%02d",i));
                }
                Files.writeString(out.resolve("pulse-times.json"),ConfigManager.JSON.toJson(frames));
                pass("DUEL-LOCAL-PIPELINE","Actual singleplayer server game-message/title packets drove recording, ordered detection and one visual notification; not a PvP Legacy live match");
                world.getServer().runOnServer(server->server.getPlayerList().getPlayers().getFirst().connection.send(new ClientboundSetTitleTextPacket(Component.literal("Fight!"))));
                ctx.waitTicks(3);check(app.notifications().triggered()==before+1,"Duplicate title must not notify again");
                world.getServer().runOnServer(server->{var p=server.getPlayerList().getPlayers().getFirst();p.sendSystemMessage(Component.literal(p.getName().getString()+" won the game."));});
                ctx.waitFor(mc->app.duels().machine().state()==DuelStateMachine.State.ENDED);
                ctx.runOnClient(mc->{mc.gui.clearTitles();app.pulse().clear();});
                ctx.getInput().pressKey(GLFW.GLFW_KEY_F9);ctx.waitTicks(4);
                check(ctx.computeOnClient(mc->mc.screen instanceof DuelTimelineScreen),"F9 opens timeline");
                var data=ctx.computeOnClient(mc->((DuelTimelineScreen)mc.screen).recording());
                check(data.rows.stream().anyMatch(r->r.source==Source.MARKER),"Native marker hotkey captured");
                check(data.rows.stream().anyMatch(r->r.text.equals("Starting in 1 seconds.")),"Last countdown value retained");
                check(data.rows.stream().allMatch(r->r.role==Role.NONE),"Suggestions are unapproved initially");
                shot(ctx,"timeline-unlabelled");
                ctx.runOnClient(mc->{
                    var target=mc.screen.children().stream().filter(w->w instanceof GlassDropdown<?> d&&d.context().endsWith("Fight!")).findFirst().orElseThrow();
                    mc.screen.setFocused(target);((Button)target).onPress(new MouseButtonInfo(0,0));
                });ctx.waitTicks(2);
                for(int i=0;i<3;i++){ctx.getInput().pressKey(GLFW.GLFW_KEY_DOWN);ctx.waitTick();}
                ctx.getInput().pressKey(GLFW.GLFW_KEY_ENTER);ctx.waitTicks(2);
                check(data.rows.stream().anyMatch(r->r.text.equals("Fight!")&&r.change==Change.APPEARED&&r.role==Role.MATCH_START),"Inline dropdown is keyboard accessible");
                click(ctx,tr("undo"));check(data.selectedRules().isEmpty(),"Undo restores the initial inline label");
                pass("TIMELINE-KEYBOARD","Inline event roles can be chosen with keyboard arrows and Enter");
                click(ctx,tr("duel.suggestions"));
                check(data.selectedRules().stream().anyMatch(r->r.role==Role.MATCH_START),"Accepted suggestions label the start");
                shot(ctx,"timeline-labelled");
                click(ctx,tr("undo"));check(data.selectedRules().isEmpty(),"Undo suggestions as one action");
                click(ctx,tr("redo"));check(!data.selectedRules().isEmpty(),"Redo restores labels");
                pass("TIMELINE-UNDO","Native buttons accepted suggestions, undid and redid the entire batch");
                ctx.runOnClient(mc->{mc.options.guiScale().set(3);mc.resizeDisplay();});ctx.waitTicks(4);
                ctx.runOnClient(mc->{for(var child:mc.screen.children())if(child instanceof AbstractWidget b&&b.visible)
                    check(b.getX()>=0&&b.getY()>=0&&b.getX()+b.getWidth()<=mc.screen.width&&b.getY()+b.getHeight()<=mc.screen.height,"Timeline control outside compact screen");});
                shot(ctx,"timeline-compact");
                ctx.runOnClient(mc->{mc.options.guiScale().set(2);mc.resizeDisplay();});ctx.waitTicks(3);
                click(ctx,tr("duel.timeline.use",data.selectedRules().size()));
                check(ctx.computeOnClient(mc->mc.screen instanceof DuelStudioScreen),"Rules return to a profile draft");
                check(ctx.computeOnClient(mc->((DuelStudioScreen)mc.screen).selectedProfile().reviewed),"Start was reviewed by labelling");
                click(ctx,tr("apply"));check(app.duelWorkspace().config().servers.stream().anyMatch(p->p.id.equals(profile.id)&&p.reviewed),"Apply persists reviewed rules");
                pass("PROFILE-DRAFT","Timeline rules were applied to a draft, then explicitly saved; HUD config unchanged");
                check(app.config().get().keySize==hud.keySize,"HUD configuration is independent");
                var imported=ConfigManager.JSON.fromJson(ConfigManager.JSON.toJson(app.duelWorkspace().config().servers.stream().filter(p->p.id.equals(profile.id)).findFirst().orElseThrow()),ServerDuelProfile.class);
                imported.name="Imported QA";app.duelWorkspace().exportProfile(imported);
                Path exported=app.config().directory().resolve("exports/duel-"+profile.id+".json");
                var beforeImport=ctx.computeOnClient(mc->ConfigManager.JSON.toJson(((DuelStudioScreen)mc.screen).draft()));
                ctx.runOnClient(mc->mc.screen.onFilesDrop(List.of(exported)));
                check(ctx.computeOnClient(mc->mc.screen instanceof GlassConfirmScreen),"Conflicting profile import asks before replacing");
                click(ctx,tr("cancel"));
                check(beforeImport.equals(ctx.computeOnClient(mc->ConfigManager.JSON.toJson(((DuelStudioScreen)mc.screen).draft()))),"Cancel import preserves all draft data");
                ctx.runOnClient(mc->mc.screen.onFilesDrop(List.of(exported)));click(ctx,tr("confirm"));
                check(ctx.computeOnClient(mc->((DuelStudioScreen)mc.screen).selectedProfile().name.equals("Imported QA")),"Confirmed import replaces the matching draft profile");
                click(ctx,tr("apply"));
                pass("PROFILE-IMPORT-CONFLICT","Valid import detects an existing server, supports cancel, and replaces only after confirmation/apply");
                var snapshot=ctx.computeOnClient(mc->ConfigManager.JSON.toJson(((DuelStudioScreen)mc.screen).draft()));
                Path malformed=app.config().directory().resolve("qa-invalid-server-profile.json");Files.writeString(malformed,"{broken");
                ctx.runOnClient(mc->mc.screen.onFilesDrop(List.of(malformed)));
                check(snapshot.equals(ctx.computeOnClient(mc->ConfigManager.JSON.toJson(((DuelStudioScreen)mc.screen).draft()))),"Invalid imported profile preserves the draft");
                shot(ctx,"profile-import-error");
                pass("PROFILE-IMPORT","Malformed server-profile import rejected without altering the working draft");
                ctx.runOnClient(mc->{mc.getLanguageManager().setSelected("ru_ru");mc.options.languageCode="ru_ru";mc.reloadResourcePacks();});
                ctx.waitFor(mc->mc.getOverlay()==null&&I18n.get("expertpvp.apply").equals("Применить"),400);
                ctx.runOnClient(mc->app.openDuelStudio(null));ctx.waitTicks(8);shot(ctx,"profiles-ru");
                ctx.runOnClient(mc->((DuelStudioScreen)mc.screen).openTimeline(data));ctx.waitTicks(6);shot(ctx,"timeline-ru");
                pass("STUDIO-RU-EN","Server profiles and the actual timeline rendered in English/Russian and compact GUI");
                ctx.setScreen(()->null);
            }
            pass("BUILD","Remapped release client completed the new studio workflow");
        }catch(Throwable ex){results.put("FAILURE",ex.toString());save();throw new RuntimeException(ex);}
        finally{
            ctx.runOnClient(mc->{
                app.pulse().clear();app.config().apply(hud);
                try{app.applyDuelProfiles(original);}catch(Exception ex){throw new RuntimeException(ex);}
                mc.setScreen(null);mc.getLanguageManager().setSelected("en_us");mc.options.languageCode="en_us";mc.reloadResourcePacks();
            });
            ctx.waitFor(mc->mc.getOverlay()==null,400);
        }
    }
}
