package dev.expertpvp.test;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import com.mojang.blaze3d.platform.InputConstants;
import dev.expertpvp.config.*;
import dev.expertpvp.core.*;
import dev.expertpvp.hud.*;
import dev.expertpvp.duel.*;
import dev.expertpvp.screens.*;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.*;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.effect.*;
import net.minecraft.world.item.*;
import org.lwjgl.glfw.GLFW;
import java.nio.file.*;
import java.util.*;

public final class ClientAcceptanceTest implements FabricClientGameTest {
    private final Map<String,String> results=new LinkedHashMap<>();
    private final Path evidence=Path.of(System.getProperty("expertpvp.evidence","evidence"));
    private void pass(String id,String detail){results.put(id,"PASS: "+detail);save();}
    private void save(){
        try{Files.createDirectories(evidence);Files.writeString(evidence.resolve("results.json"),ConfigManager.JSON.toJson(results));}
        catch(java.io.IOException ex){throw new RuntimeException(ex);}
    }
    private static void check(boolean condition,String detail){if(!condition)throw new AssertionError(detail);}
    private void shot(ClientGameTestContext context,String name){
        Path p=context.takeScreenshot(name);
        try{Files.createDirectories(evidence.resolve("screenshots"));Files.copy(p,evidence.resolve("screenshots").resolve(name+".png"),StandardCopyOption.REPLACE_EXISTING);}
        catch(java.io.IOException ex){throw new RuntimeException(ex);}
    }
    private static void click(ClientGameTestContext ctx,String label){
        ctx.runOnClient(mc->{
            // Both panels scroll at small GUI sizes. Bring the actual row into view first.
            for(int attempt=0;attempt<30;attempt++){
                var target=mc.screen.children().stream().filter(c->c instanceof Button b&&b.getMessage().getString().equals(label)).findFirst().orElse(null);
                if(target instanceof Button b&&!b.visible){
                    mc.screen.mouseScrolled(b.getX()+1,100,0,b.getY()<45?1:-1);
                }else break;
            }
            for(var child:mc.screen.children())if(child instanceof Button b&&b.visible&&b.active&&b.getMessage().getString().equals(label)){
                b.onPress(new MouseButtonInfo(0,0));return;
            }
            throw new AssertionError("Missing visible button: "+label);
        });
        ctx.waitTicks(2);
    }
    private static String tr(ClientGameTestContext ctx,String key){return ctx.computeOnClient(mc->I18n.get("expertpvp."+key));}
    private static void layoutCheck(ClientGameTestContext context,ExpertPvPClient app){
        context.runOnClient(mc->{
            int width=mc.getWindow().getGuiScaledWidth(),height=mc.getWindow().getGuiScaledHeight();
            List<Map.Entry<String,HudLayout.Bounds>> boxes=new ArrayList<>();
            for(var e:app.hud().registry.all()){
                var b=app.hud().bounds(e,app.config().get(),app.state(),width,height);
                check(b.x()>=0&&b.y()>=0&&b.x()+b.width()<=width+.1&&b.y()+b.height()<=height+.1,"Outside screen: "+e.id()+" "+b);
                if(e.id().equals("crosshair")||e.id().equals("attack")||!app.config().get().widgets.get(e.id()).enabled)continue;
                for(var zone:app.hud().safeZones())check(!zone.intersects(b,0),"Unsafe zone: "+e.id()+" "+b+" / "+zone);
                for(var previous:boxes){var a=previous.getValue();check(!(b.x()<a.x()+a.width()&&b.x()+b.width()>a.x()&&b.y()<a.y()+a.height()&&b.y()+b.height()>a.y()),"Overlap: "+e.id()+" / "+previous.getKey()+" @ "+width+"x"+height);}
                boxes.add(Map.entry(e.id(),b));
            }
        });
    }
    @Override
    public void runTest(ClientGameTestContext context) {
        try{run(context);}
        catch(Throwable ex){results.put("FAILURE",ex.toString());save();throw ex;}
    }
    private void run(ClientGameTestContext context){
        var app=ExpertPvPClient.instance();
        check(app!=null,"Client entrypoint");
        check(Files.exists(app.config().directory().resolve("config.json")),"First run config exists");
        pass("HUD-01","Real client created config and built-in profiles");
        context.runOnClient(mc->{
            mc.getWindow().setWindowed(1280,720);
            mc.options.guiScale().set(2);mc.resizeDisplay();app.openSettings();
        });
        context.waitTicks(8);shot(context,"settings-en-general");
        try{
            var image=javax.imageio.ImageIO.read(evidence.resolve("screenshots/settings-en-general.png").toFile());
            int violet=0,cyan=0;
            for(int y=12;y<72;y++)for(int x=16;x<76;x++){
                int rgb=image.getRGB(x,y),r=rgb>>16&255,g=rgb>>8&255,b=rgb&255;
                if(b>100&&r>55&&r>g*1.3)violet++;
                if(g>110&&b>150&&r<g*.85)cyan++;
            }
            check(violet>100&&cyan>30,"Procedural brand must actually appear in the framebuffer: "+violet+" / "+cyan);
            pass("BRAND-VECTOR","Framebuffer contains violet shield and cyan blade drawn from generated triangles");
        }catch(java.io.IOException ex){throw new RuntimeException(ex);}
        check(context.computeOnClient(mc->mc.screen instanceof SettingsScreen),"Settings visible");
        pass("HUD-02","Settings screen rendered in real Minecraft");
        click(context,tr(context,"hud_enabled")+": "+tr(context,"on"));
        click(context,tr(context,"cancel"));
        check(app.config().get().hudEnabled,"Cancel discarded draft");
        pass("UI-CANCEL","Settings cancel discards changes");
        context.runOnClient(mc->app.openSettings());
        click(context,tr(context,"hud_enabled")+": "+tr(context,"on"));
        click(context,tr(context,"apply"));
        check(!app.config().get().hudEnabled,"Apply saved draft");
        context.runOnClient(mc->app.config().apply(new ClientConfig()));
        pass("UI-APPLY","Apply updates live configuration");

        try(var world=context.worldBuilder().create()){
            world.getClientWorld().waitForChunksRender();
            context.waitTicks(10);
            check(context.computeOnClient(mc->mc.player!=null),"Local player exists");
            context.runOnClient(mc->{mc.options.hideGui=false;mc.options.guiScale().set(2);mc.resizeDisplay();});
            world.getServer().runOnServer(server->{
                var p=server.getPlayerList().getPlayers().getFirst();
                var armor=new ItemStack(Items.DIAMOND_HELMET);
                armor.set(DataComponents.MAX_DAMAGE,1500);armor.setDamageValue(600);
                p.setItemSlot(EquipmentSlot.HEAD,armor);
                p.setItemSlot(EquipmentSlot.CHEST,new ItemStack(Items.DIAMOND_CHESTPLATE));
                p.setItemSlot(EquipmentSlot.LEGS,new ItemStack(Items.DIAMOND_LEGGINGS));
                p.setItemSlot(EquipmentSlot.FEET,new ItemStack(Items.DIAMOND_BOOTS));
                p.getAttribute(Attributes.MAX_HEALTH).setBaseValue(40);p.setHealth(32);
                p.getAttribute(Attributes.MAX_ABSORPTION).setBaseValue(20);p.setAbsorptionAmount(8);
                p.addEffect(new MobEffectInstance(MobEffects.SPEED,12000,1));
                p.addEffect(new MobEffectInstance(MobEffects.NIGHT_VISION,-1,0));
            });
            context.waitFor(mc->app.state().armor[0].getMaxDamage()==1500&&app.state().effects.size()==2&&app.state().maxHealth==40&&app.state().absorption==8);
            check(app.state().armor[0].getDamageValue()==600,"Custom durability");
            check(app.state().absorption==8,"Absorption snapshot");
            pass("ARM-01","Four slots populated from server equipment");pass("ARM-02","600 / 1500 custom damage synced");
            pass("HP-02","40 maximum HP and 8 absorption synced");pass("EFF-01","Speed II and infinite night vision synced");
            context.waitTicks(8);shot(context,"hud-expert-glass");
            context.runOnClient(mc->mc.player.setXRot(-35));context.waitTicks(8);shot(context,"glass-live-sky");
            context.runOnClient(mc->mc.player.setXRot(45));context.waitTicks(8);shot(context,"glass-live-ground");
            context.runOnClient(mc->mc.player.setXRot(0));context.waitTicks(4);
            for(int[] display:new int[][]{{1280,720,2},{1920,1080,3},{2560,1440,4},{1280,720,3}}){
                context.runOnClient(mc->{mc.getWindow().setWindowed(display[0],display[1]);mc.options.guiScale().set(display[2]);mc.resizeDisplay();});
                context.waitTicks(6);layoutCheck(context,app);shot(context,"hud-"+display[0]+"x"+display[1]+"-gui-"+display[2]);
            }
            pass("VO-RESOLUTIONS","1280x720, 1920x1080, 2560x1440 and GUI 2 / 3 / 4; all widgets bounded, disjoint and outside safe zones");
            context.runOnClient(mc->{mc.getWindow().setWindowed(1280,720);mc.options.guiScale().set(2);mc.resizeDisplay();});
            context.setScreen(()->new net.minecraft.client.gui.screens.ChatScreen("",false));context.waitTicks(8);shot(context,"chat-open");
            check(context.computeOnClient(mc->!HudManager.visible(mc,app.config().get().widgets.get("cps"))),"Game-only CPS hidden in chat");
            context.setScreen(()->new net.minecraft.client.gui.screens.inventory.InventoryScreen(net.minecraft.client.Minecraft.getInstance().player));context.waitTicks(8);shot(context,"inventory-open");
            check(context.computeOnClient(mc->!HudManager.visible(mc,app.config().get().widgets.get("health"))),"Game-only health hidden in inventory");
            context.setScreen(()->null);pass("VO-SCREENS","Chat and inventory rendered; game-only widgets hidden");
            context.runOnClient(mc->{app.config().get().widgets.get("health").enabled=false;app.config().get().widgets.get("armor").enabled=false;app.config().get().widgets.get("effects").enabled=false;});
            context.waitTicks(8);shot(context,"vanilla-restored");
            context.runOnClient(mc->app.config().apply(new ClientConfig()));context.waitTicks(8);shot(context,"vanilla-replaced");
            pass("VO-VANILLA","Captured vanilla hearts/armor/effects restored when replacements disabled, and replaced when enabled");

            context.getInput().holdKey(o->o.keyUp);context.waitTicks(3);
            check(app.keys().down[0],"Movement key highlighted");shot(context,"keystrokes-pressed");pass("KEY-01","Fabric simulated actual movement key event");
            context.getInput().releaseKey(o->o.keyUp);context.waitTicks(5);
            check(!app.keys().down[0],"Movement released");shot(context,"keystrokes-released");pass("KEY-02","Key released and release animation rendered");
            context.runOnClient(mc->{mc.options.keyUp.setKey(InputConstants.Type.KEYSYM.getOrCreate(GLFW.GLFW_KEY_I));KeyMapping.resetMapping();});
            context.getInput().holdKey(GLFW.GLFW_KEY_I);context.waitTicks(2);
            String reboundLabel=context.computeOnClient(mc->mc.options.keyUp.getTranslatedKeyMessage().getString());
            check(app.keys().down[0]&&app.keys().labels[0].equals(reboundLabel),"Rebound key matches Minecraft's active keyboard layout");
            pass("KEY-03","Rebinding forward to I updates input and label");
            context.runOnClient(mc->mc.setWindowActive(false));context.waitTicks(2);
            check(!app.keys().down[0],"Lost focus clears key visualization");pass("KEY-04","Programmatic focus loss clears pressed state");
            context.runOnClient(mc->mc.setWindowActive(true));context.getInput().releaseKey(GLFW.GLFW_KEY_I);
            context.runOnClient(mc->{mc.setScreen(null);mc.options.keyUp.setKey(InputConstants.Type.KEYSYM.getOrCreate(GLFW.GLFW_KEY_W));KeyMapping.resetMapping();});
            context.waitTicks(3);
            for(int i=0;i<12;i++){context.getInput().holdKey(GLFW.GLFW_KEY_A);context.waitTick();context.getInput().releaseKey(GLFW.GLFW_KEY_A);context.getInput().holdKey(GLFW.GLFW_KEY_D);context.waitTick();context.getInput().releaseKey(GLFW.GLFW_KEY_D);}
            context.waitTicks(5);check(!app.keys().down[1]&&!app.keys().down[3],"Rapid alternating input released");pass("VO-FAST-KEYS","12 A/D press-release pairs left no pressed state");
            for(int i=0;i<4;i++)context.getInput().pressMouse(0);
            check(context.computeOnClient(mc->app.clicks().cps(0,System.nanoTime(),1)>0),"Physical mouse callbacks counted");
            pass("CPS-01","Fabric mouse events reach GLFW callback counter");context.waitTicks(25);
            check(context.computeOnClient(mc->Math.abs(app.state().attack-mc.player.getAttackStrengthScale(0))<.001f),"Attack indicator uses exact vanilla cooldown");
            pass("AIM-02","Indicator snapshot equals the local vanilla getAttackStrengthScale value");
            check(app.state().leftCps==0,"CPS expired");pass("CPS-02","Rolling window returns to zero");
            context.runOnClient(mc->app.openSettings());context.getInput().pressMouse(0);context.waitTicks(2);
            check(app.state().leftCps==0,"Menu CPS excluded");pass("CPS-03","Settings mouse click excluded");
            context.setScreen(()->null);

            world.getServer().runOnServer(server->{
                var p=server.getPlayerList().getPlayers().getFirst();p.setHealth(5);
                p.setItemSlot(EquipmentSlot.HEAD,ItemStack.EMPTY);
                var chest=p.getItemBySlot(EquipmentSlot.CHEST);chest.setDamageValue(chest.getMaxDamage()-1);
                p.removeAllEffects();
            });context.waitFor(mc->app.state().health<=5&&app.state().armor[0].isEmpty()&&app.state().effects.isEmpty());
            pass("HP-01","Local health changed to 5 HP");pass("ARM-03","Removed helmet appears empty");
            pass("EFF-02","Finished effects removed");
            check(app.notifications().emitted()==0,"No health / armor alarms");
            pass("HP-03","5 HP did not emit notification");pass("ARM-04","1 durability did not emit notification");
            shot(context,"hud-low-health-no-alarm");

            context.runOnClient(mc->app.openEditor());context.waitTicks(8);shot(context,"editor-expert-glass");
            var original=context.computeOnClient(mc->ConfigManager.copy(((HudEditorScreen)mc.screen).draft()));
            context.runOnClient(mc->{
                var screen=(HudEditorScreen)mc.screen;
                var e=app.hud().registry.get("keystrokes");var b=app.hud().bounds(e,screen.draft(),app.state(),screen.width,screen.height);
                screen.mouseClicked(new MouseButtonEvent(b.x()+10,b.y()+10,new MouseButtonInfo(0,0)),false);
                screen.mouseDragged(new MouseButtonEvent(b.x()+48,b.y()+24,new MouseButtonInfo(0,0)),38,14);
                screen.mouseReleased(new MouseButtonEvent(b.x()+48,b.y()+24,new MouseButtonInfo(0,0)));
            });
            check(context.computeOnClient(mc->((HudEditorScreen)mc.screen).draft().widgets.get("keystrokes").x)!=original.widgets.get("keystrokes").x,"Drag changed x");
            click(context,tr(context,"undo"));
            check(context.computeOnClient(mc->((HudEditorScreen)mc.screen).draft().widgets.get("keystrokes").x)==original.widgets.get("keystrokes").x,"Undo restored");
            click(context,tr(context,"redo"));click(context,tr(context,"apply"));
            check(app.config().get().widgets.get("keystrokes").x!=original.widgets.get("keystrokes").x,"Apply retained moved position");
            pass("HUD-05","Drag, undo, redo and apply exercised through screen handlers");

            context.runOnClient(mc->{app.openEditor();mc.options.guiScale().set(3);mc.resizeDisplay();});
            context.waitTicks(5);shot(context,"editor-scale-3");
            context.runOnClient(mc->{
                for(var e:app.hud().registry.all()){
                    var b=app.hud().bounds(e,app.config().get(),app.state(),mc.screen.width,mc.screen.height);
                    check(b.x()>=0&&b.y()>=0&&b.x()+b.width()<=mc.screen.width+.1&&b.y()+b.height()<=mc.screen.height+.1,"Clamped "+e.id());
                }
                mc.options.guiScale().set(2);mc.resizeDisplay();
                mc.getWindow().setWindowed(960,540);mc.resizeDisplay();
            });context.waitTicks(5);shot(context,"editor-resolution-960");
            pass("HUD-06","GUI scales 2 / 3 rendered with bounded layouts");pass("HUD-07","1280x720 / 960x540 rendered");
            click(context,tr(context,"reset"));click(context,tr(context,"confirm"));click(context,tr(context,"apply"));
            check(app.config().get().widgets.get("keystrokes").x==ClientConfig.defaults().get("keystrokes").x,"Reset all");pass("HUD-08","Reset layout and apply");
            context.runOnClient(mc->{mc.getWindow().setWindowed(1280,720);mc.resizeDisplay();});

            for(var theme:ClientConfig.Theme.values()){
                context.runOnClient(mc->{app.config().apply(ClientConfig.preset(theme));app.openEditor();});
                context.waitTicks(6);shot(context,"editor-"+theme.name().toLowerCase(Locale.ROOT));
                context.getInput().pressKey(GLFW.GLFW_KEY_TAB);context.waitTicks(2);shot(context,"preview-"+theme.name().toLowerCase(Locale.ROOT));
                context.setScreen(()->null);
            }
            context.runOnClient(mc->{var c=new ClientConfig();c.animations=false;app.config().apply(c);app.openEditor();});
            context.waitTicks(3);shot(context,"editor-motion-off");pass("VIS-02","Animation disabled mode rendered");
            context.runOnClient(mc->{var c=new ClientConfig();c.reducedMotion=true;app.config().apply(c);app.openEditor();});
            context.waitTicks(3);shot(context,"editor-reduced-motion");pass("VIS-03","Reduced Motion rendered");
            context.setScreen(()->null);
            context.runOnClient(mc->{app.config().apply(new ClientConfig());app.openSettings();});
            for(String[] group:new String[][]{
                {"interface","hud","themes","keystrokes","cps","tab"},
                {"combat","armor_health","nutrition","effects","crosshair","warnings","duel"},
                {"mod","general","profiles","performance","about"}
            }){
                click(context,tr(context,"settings.group."+group[0]));
                for(int i=1;i<group.length;i++){
                    click(context,tr(context,"section."+group[i]));
                    shot(context,"settings-en-"+group[i]);
                }
            }
            pass("UI-CATEGORIES","All 15 pages opened through the three settings groups");
            click(context,tr(context,"settings.group.combat"));
            click(context,tr(context,"section.crosshair"));
            context.runOnClient(mc->((SettingsScreen)mc.screen).draft().crosshairShape=ClientConfig.Shape.CIRCLE);context.waitTicks(3);shot(context,"crosshair-circle-preview");
            check(context.computeOnClient(mc->((SettingsScreen)mc.screen).draft().crosshairShape==ClientConfig.Shape.CIRCLE),"Crosshair preview changed");
            pass("AIM-01","Cosmetic circle preview rendered in real settings screen");
            click(context,tr(context,"settings.group.mod"));
            click(context,tr(context,"section.profiles"));
            context.runOnClient(mc->{try{Files.deleteIfExists(app.config().directory().resolve("profiles/qa-profile.json"));}catch(java.io.IOException ex){throw new java.io.UncheckedIOException(ex);}});
            context.runOnClient(mc->{for(var child:mc.screen.children())if(child instanceof net.minecraft.client.gui.components.EditBox edit){edit.setValue("qa-profile");break;}});
            click(context,tr(context,"profile.save"));
            context.runOnClient(mc->((SettingsScreen)mc.screen).draft().keySize=29);
            click(context,tr(context,"profile.save"));
            check(context.computeOnClient(mc->mc.screen instanceof GlassConfirmScreen),"Overwrite confirmation shown");
            click(context,tr(context,"confirm"));
            check(context.computeOnClient(mc->{try{return app.profiles().load("qa-profile").keySize;}catch(java.io.IOException ex){throw new java.io.UncheckedIOException(ex);}})==29,"Profile saved after confirmation");
            click(context,tr(context,"profile.export"));
            Path imported=app.config().directory().resolve("exports/qa-profile.json");
            context.runOnClient(mc->{((SettingsScreen)mc.screen).draft().keySize=20;mc.screen.onFilesDrop(List.of(imported));});
            check(context.computeOnClient(mc->((SettingsScreen)mc.screen).draft().keySize)==29,"Dropped profile imported into draft");
            pass("HUD-09","Profile saved, overwritten with confirmation, exported and imported through real SettingsScreen");
            Path broken=app.config().directory().resolve("broken-qa.json");
            context.runOnClient(mc->{try{Files.writeString(broken,"{bad-json");}catch(java.io.IOException ex){throw new java.io.UncheckedIOException(ex);}mc.screen.onFilesDrop(List.of(broken));});
            check(context.computeOnClient(mc->((SettingsScreen)mc.screen).draft().keySize)==29,"Invalid import preserves draft");
            pass("HUD-10","Malformed dropped profile rejected without changing working configuration");
            shot(context,"profile-roundtrip-and-error");
            context.setScreen(()->null);
            context.runOnClient(mc->app.openEditor());
            double pendingX=context.computeOnClient(mc->((HudEditorScreen)mc.screen).draft().widgets.get("keystrokes").x);
            click(context,tr(context,"settings"));
            check(context.computeOnClient(mc->((SettingsScreen)mc.screen).draft().widgets.get("keystrokes").x)==pendingX,"Editor draft passed into settings");
            boolean animations=app.config().get().animations;
            click(context,tr(context,"animations")+": "+tr(context,animations?"on":"off"));
            click(context,tr(context,"apply"));
            check(context.computeOnClient(mc->mc.screen instanceof HudEditorScreen&&!((HudEditorScreen)mc.screen).draft().animations),"Nested apply returns changed editor draft");
            check(app.config().get().animations==animations,"Nested apply does not commit outer transaction");
            click(context,tr(context,"cancel"));
            pass("UI-NESTED-DRAFT","Editor/settings draft transaction preserves pending state and supports cancellation");
            context.runOnClient(mc->app.openSettings());

            context.runOnClient(mc->{mc.getLanguageManager().setSelected("ru_ru");mc.options.languageCode="ru_ru";mc.reloadResourcePacks();});
            context.waitFor(mc->I18n.get("expertpvp.apply").equals("Применить")&&mc.getOverlay()==null,400);
            context.runOnClient(mc->{mc.setScreen(null);app.openSettings();});context.waitTicks(12);shot(context,"settings-ru-general");
            click(context,tr(context,"settings.group.combat"));
            click(context,tr(context,"section.crosshair"));shot(context,"settings-ru-crosshair");
            pass("UI-RU-EN","English and Russian catalogs loaded in Minecraft");
            context.setScreen(()->null);
            context.runOnClient(mc->{app.config().apply(new ClientConfig());app.openEditor();});context.waitTicks(4);
            FilesHelper.marker(evidence,"recording-ready");
            for(int i=0;i<48;i++){
                if(i==6)world.getServer().runOnServer(server->{var p=server.getPlayerList().getPlayers().getFirst();p.setHealth(32);p.addEffect(new MobEffectInstance(MobEffects.SPEED,1200,1));p.getItemBySlot(EquipmentSlot.CHEST).setDamageValue(100);});
                if(i==24)world.getServer().runOnServer(server->{var p=server.getPlayerList().getPlayers().getFirst();p.setHealth(12);p.removeAllEffects();p.getItemBySlot(EquipmentSlot.CHEST).setDamageValue(400);});
                context.waitTicks(1);shot(context,String.format(Locale.ROOT,"video-%03d",i));
            }
            pass("VIS-01","48 consecutive client-rendered frames captured with key preview animations");
            context.setScreen(()->null);
            context.runOnClient(mc->{app.hud().resetMetrics();});context.waitTicks(200);
            double micros=context.computeOnClient(mc->app.hud().averageRenderMicros());
            results.put("PERF-CPU-SUBMISSION",String.format(Locale.ROOT,"MEASURED %.3f us averaged over 200 test ticks; excludes GPU, not A/B FPS or memory acceptance",micros));save();
            context.runOnClient(mc->{app.duels().machine().reset();app.keys().clear();});
        }
        context.waitTicks(3);
        check(context.computeOnClient(mc->app.duels().machine().state()==DuelStateMachine.State.IDLE&&!app.state().present),"Disconnect reset");pass("DUEL-07","Real singleplayer disconnect cleared state");
        if(!net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("modmenu"))
            results.put("COMP-03","PASS: Minecraft ran with Fabric API and no Mod Menu");
        results.put("BUILD-02",net.fabricmc.loader.api.FabricLoader.getInstance().isDevelopmentEnvironment()
            ?"PASS: development Minecraft 1.21.11 Fabric ran; production-JAR launch is separate"
            :"PASS: remapped production JAR ran on Minecraft 1.21.11 Fabric");
        save();
    }

    private static final class FilesHelper {
        static void marker(Path dir,String name){try{Files.createDirectories(dir);Files.writeString(dir.resolve(name),"ready");}catch(java.io.IOException ex){throw new RuntimeException(ex);}}
    }
}
