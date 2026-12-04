package dev.expertpvp.screens;

import dev.expertpvp.i18n.UiText;
import dev.expertpvp.visual.ThemeManager;
import dev.expertpvp.awareness.AwarenessSettings;
import dev.expertpvp.awareness.CombatWarnings;
import dev.expertpvp.awareness.NutritionHud;

import dev.expertpvp.config.*;
import dev.expertpvp.core.ExpertPvPClient;
import dev.expertpvp.visual.*;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.*;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;
import java.nio.file.Path;
import java.util.*;
import java.util.function.*;

public final class SettingsScreen extends Screen {
    private enum SettingsGroup {
        MOD("general","profiles","performance","about"),
        INTERFACE("hud","themes","keystrokes","cps","tab"),
        COMBAT("armor_health","nutrition","effects","crosshair","warnings","duel");

        private final List<String> pages;
        SettingsGroup(String... pages){this.pages=List.of(pages);}
        String label(){return tr("settings.group."+name().toLowerCase(Locale.ROOT));}
    }
    private final ExpertPvPClient app;
    private final Screen parent;
    private final Consumer<ClientConfig> applyDraft;
    private ClientConfig draft;
    private final List<AbstractWidget> rows = new ArrayList<>(), navigation = new ArrayList<>();
    private final EnumMap<SettingsGroup,AbstractWidget> groupButtons=new EnumMap<>(SettingsGroup.class);
    private final EnumMap<SettingsGroup,String> lastPages=new EnumMap<>(SettingsGroup.class);
    private SettingsGroup selectedGroup=SettingsGroup.MOD, expandedGroup=SettingsGroup.MOD;
    private String section="general";
    private AbstractWidget selectedNav;
    private int scroll, navScroll, left, contentWidth;
    private String selectedWidget = "keystrokes", status = "", profileName = "my-profile";
    private EditBox nameBox;
    private final GlassTooltip tooltip=new GlassTooltip();
    private final AnimationEngine.Channel navPosition=new AnimationEngine.Channel();
    private long opened = System.nanoTime();

    public SettingsScreen(Screen parent, ExpertPvPClient app) {
        this(parent,app,dev.expertpvp.appearance.ThemeEngine.legacyDraft(app.appearance().get(),app.config().get(),null,null,null),app::applyLegacyConfig);
    }
    public SettingsScreen(Screen parent,ExpertPvPClient app,ClientConfig initial,Consumer<ClientConfig> applyDraft){
        super(Component.translatable("expertpvp.settings"));this.parent=parent;this.app=app;this.applyDraft=applyDraft;
        draft=ConfigManager.copy(initial);
    }
    public ClientConfig draft() { return draft; }
    public void synchronizeGlobalAppearance(dev.expertpvp.appearance.AppearanceState state){var resolved=dev.expertpvp.appearance.ThemeEngine.resolve(state,draft,null,null,null);draft.theme=resolved.theme();draft.accent=resolved.color(dev.expertpvp.appearance.AppearanceState.Token.ACCENT1)&0xFFFFFF;draft.secondaryAccent=resolved.color(dev.expertpvp.appearance.AppearanceState.Token.ACCENT2)&0xFFFFFF;}
    private static String tr(String key,Object...args) { return I18n.get("expertpvp."+key,args); }
    private static String enumText(Enum<?> value) { return tr("value."+value.name().toLowerCase(Locale.ROOT)); }
    private GlassButton button(int x,int y,int w,int h,String label,Runnable action) {
        return addRenderableWidget(new GlassButton(x,y,w,h,Component.literal(label),action,()->draft));
    }
    @Override protected void init() {
        rows.clear(); navigation.clear(); groupButtons.clear(); selectedNav=null; nameBox=null;
        left=Math.min(140,Math.max(108,width/4))+12; contentWidth=Math.min(340,width-left-18);
        for(SettingsGroup group:SettingsGroup.values()){
            var heading=button(10,0,left-22,20,group.label(),()->toggleGroup(group));
            navigation.add(heading);
            groupButtons.put(group,heading);
            if(group!=expandedGroup){
                if(group==selectedGroup)selectedNav=heading;
                continue;
            }
            for(String page:group.pages){
                var entry=button(23,0,left-35,18,tr("section."+page),()->selectPage(group,page));
                navigation.add(entry);
                if(page.equals(section))selectedNav=entry;
            }
        }
        int bw=Math.min(100,(width-40)/3);
        button(width-3*bw-22,height-30,bw,22,tr("apply"),()->{
            applyDraft.accept(ConfigManager.copy(draft)); minecraft.setScreen(parent);
        });
        button(width-2*bw-16,height-30,bw,22,tr("cancel"),this::onClose);
        button(width-bw-10,height-30,bw,22,tr("reset"),()->minecraft.setScreen(new GlassConfirmScreen(this,Component.translatable("expertpvp.reset.confirm"),()->{
            draft=new ClientConfig();scroll=0;status=tr("reset.pending");rebuildWidgets();
        },()->draft)));
        switch(section) {
            case "general" -> {
                action(UiText.tr("expertpvp.ui.music_local_player_fd732fa3"),()->minecraft.setScreen(new MusicScreen(this,app)));
                action(UiText.tr("expertpvp.ui.combat_analytics_and_replays_b469d9dd"),()->app.openReplayLibrary(this));
                action(UiText.tr("expertpvp.ui.take_the_introduction_tour_a6bd8729"),()->app.openFirstRun(this,true));
                toggle("hud_enabled",()->draft.hudEnabled,v->draft.hudEnabled=v);
                toggle("animations",()->draft.animations,v->draft.animations=v);
                toggle("reduced_motion",()->draft.reducedMotion,v->draft.reducedMotion=v);
                toggle("safe_zones",()->draft.safeZones,v->draft.safeZones=v);
                toggle("avoid_overlap",()->draft.avoidOverlap,v->draft.avoidOverlap=v);
                action(tr("editor"),()->minecraft.setScreen(new HudEditorScreen(this,app,draft,c->{draft=c;scroll=0;})));
                action(tr("hotkeys"),()->minecraft.setScreen(new net.minecraft.client.gui.screens.options.controls.KeyBindsScreen(this,minecraft.options)));
                info(tr("language.follows_game"));
            }
            case "hud" -> {
                for (String id : ClientConfig.WIDGETS) toggle("widget."+id,()->draft.widgets.get(id).enabled,v->draft.widgets.get(id).enabled=v);
                toggle("hide_vanilla_health",()->draft.hideVanillaHealth,v->draft.hideVanillaHealth=v);
                toggle("hide_vanilla_armor",()->draft.hideVanillaArmor,v->draft.hideVanillaArmor=v);
                toggle("hide_vanilla_effects",()->draft.hideVanillaEffects,v->draft.hideVanillaEffects=v);
                action(tr("widget.select")+": "+tr("widget."+selectedWidget),()->{
                    selectedWidget=ClientConfig.WIDGETS[(Arrays.asList(ClientConfig.WIDGETS).indexOf(selectedWidget)+1)%ClientConfig.WIDGETS.length]; rebuildWidgets();
                });
                var w=draft.widgets.get(selectedWidget);
                slider("scale",w.scale,.5,3,.05,v->w.scale=(float)v);
                slider("opacity",w.opacity,.1,1,.05,v->w.opacity=(float)v);
                cycle("anchor",w.anchor,ClientConfig.Anchor.values(),v->w.anchor=v);
                cycle("visibility",w.visibility,ClientConfig.Visibility.values(),v->w.visibility=v);
                action(tr("theme")+": "+(w.theme==null?tr("inherit"):enumText(w.theme)),()->{
                    w.theme=w.theme==null?ClientConfig.Theme.EXPERT_GLASS:w.theme==ClientConfig.Theme.CLASSIC?null:ClientConfig.Theme.values()[w.theme.ordinal()+1]; rebuildWidgets();
                });
                slider("layer",w.layer,-100,100,1,v->w.layer=(int)v);
                action(tr("reset.selected"),()->{draft.widgets.put(selectedWidget,ClientConfig.defaults().get(selectedWidget));rebuildWidgets();});
            }
            case "keystrokes" -> {
                toggle("widget.keystrokes",()->draft.widgets.get("keystrokes").enabled,v->draft.widgets.get("keystrokes").enabled=v);
                slider("key_size",draft.keySize,16,40,1,v->draft.keySize=(int)v);
                slider("key_gap",draft.keyGap,1,10,1,v->draft.keyGap=(int)v);
                toggle("key_glow",()->draft.keyGlow,v->draft.keyGlow=v);
                toggle("standard_labels",()->draft.standardKeyLabels,v->draft.standardKeyLabels=v);
                toggle("compact_keys",()->draft.compactKeys,v->draft.compactKeys=v);
                info(tr("keys.actual"));
            }
            case "cps" -> {
                toggle("widget.cps",()->draft.widgets.get("cps").enabled,v->draft.widgets.get("cps").enabled=v);
                toggle("combined_cps",()->draft.combinedCps,v->draft.combinedCps=v);
                slider("cps_window",draft.cpsWindow,.25,5,.25,v->draft.cpsWindow=v);
                toggle("compact_metrics",()->draft.compactMetrics,v->draft.compactMetrics=v);
            }
            case "armor_health" -> {
                toggle("widget.armor",()->draft.widgets.get("armor").enabled,v->draft.widgets.get("armor").enabled=v);
                toggle("widget.health",()->draft.widgets.get("health").enabled,v->draft.widgets.get("health").enabled=v);
                cycle("durability",draft.durability,ClientConfig.Durability.values(),v->draft.durability=v);
                cycle("health_style",draft.healthStyle,ClientConfig.HealthStyle.values(),v->draft.healthStyle=v);
            }
            case "effects" -> {
                toggle("widget.effects",()->draft.widgets.get("effects").enabled,v->draft.widgets.get("effects").enabled=v);
                toggle("effect_names",()->draft.effectNames,v->draft.effectNames=v);
                toggle("effects_horizontal",()->draft.effectsHorizontal,v->draft.effectsHorizontal=v);
                var expiry=draft.awareness.effects;
                toggle("awareness.expiry",()->expiry.enabled,v->expiry.enabled=v);
                slider("awareness.expiry_seconds",expiry.seconds,1,120,1,v->expiry.seconds=(int)v);
                slider("awareness.glow",expiry.intensity,0,1,.05,v->expiry.intensity=(float)v);
                awarenessColor("color",expiry.color,v->expiry.color=v);
            }
            case "crosshair" -> {
                toggle("widget.crosshair",()->draft.widgets.get("crosshair").enabled,v->draft.widgets.get("crosshair").enabled=v);
                toggle("widget.attack",()->draft.widgets.get("attack").enabled,v->draft.widgets.get("attack").enabled=v);
                cycle("shape",draft.crosshairShape,ClientConfig.Shape.values(),v->draft.crosshairShape=v);
                slider("size",draft.crosshairSize,1,20,1,v->draft.crosshairSize=(int)v);
                slider("thickness",draft.crosshairThickness,1,6,1,v->draft.crosshairThickness=(int)v);
                slider("gap",draft.crosshairGap,0,20,1,v->draft.crosshairGap=(int)v);
                toggle("center_dot",()->draft.crosshairDot,v->draft.crosshairDot=v);
                color("color",draft.crosshairColor,v->draft.crosshairColor=v);
                slider("opacity",draft.widgets.get("crosshair").opacity,.1,1,.05,v->draft.widgets.get("crosshair").opacity=(float)v);
            }
            case "duel" -> {
                toggle("duel_enabled",()->draft.duelEnabled,v->draft.duelEnabled=v);
                info(tr("duel.volume.independent"));
                action(tr("duel.studio"),()->app.openDuelStudio(this));
                action(tr(app.recorder().active()?"duel.record.stop":"duel.record.start"),()->{
                    if(app.recorder().active())app.finishRecording(true);
                    else if(!app.beginRecording(this))status=tr("duel.record.need_world");
                });
                info(tr("duel.studio.hint"));
                info(tr("duel.background"));
            }
            case "warnings" -> {
                action(tr("awareness.preview_all"),()->minecraft.setScreen(new WarningPreviewScreen(this,draft,7,false)));
                for(var kind:AwarenessSettings.Warning.values()) {
                    String key="awareness."+kind.name().toLowerCase(Locale.ROOT);
                    var alert=draft.awareness.alert(kind);
                    info(tr(key));
                    toggle("awareness.enabled",()->alert.enabled,v->alert.enabled=v);
                    slider(kind==AwarenessSettings.Warning.HUNGER?"awareness.hunger_threshold":"awareness.percent_threshold",
                        alert.threshold,1,kind==AwarenessSettings.Warning.HUNGER?20:100,1,v->alert.threshold=(int)v);
                    awarenessColor("color",alert.color,v->alert.color=v);
                    slider("awareness.glow",alert.glow,0,1,.05,v->alert.glow=(float)v);
                    slider("awareness.motion",alert.motion,0,1,.05,v->alert.motion=(float)v);
                    toggle("awareness.sound",()->alert.sound,v->alert.sound=v);
                    slider("awareness.volume",alert.volume,0,1,.05,v->alert.volume=(float)v);
                    action(tr("awareness.preview"),()->minecraft.setScreen(new WarningPreviewScreen(this,draft,1<<kind.ordinal(),false)));
                    action(tr("awareness.listen"),()->CombatWarnings.play(minecraft,kind,alert.volume));
                    action(tr("reset.selected"),()->{draft.awareness.reset(kind);rebuildWidgets();});
                }
            }
            case "tab" -> {
                var tab=draft.awareness.tab;
                toggle("awareness.numeric_ping",()->tab.enabled,v->tab.enabled=v);
                toggle("awareness.colored_ping",()->tab.colored,v->tab.colored=v);
                action(tr("awareness.palette"),()->minecraft.setScreen(new WarningPreviewScreen(this,draft,0,true)));
                for(int i=0;i<4;i++){
                    int stop=i;
                    slider("awareness.stop_"+(i+1),tab.stops[i],0,9999,1,v->tab.stop(stop,(int)v));
                    awarenessColor("awareness.stop_"+(i+1),tab.colors[i],v->tab.colors[stop]=v);
                }
                action(tr("reset.selected"),()->{draft.awareness.tab=new AwarenessSettings.Tab();rebuildWidgets();});
            }
            case "nutrition" -> {
                toggle("awareness.food_hud",()->draft.awareness.foodHud,v->draft.awareness.foodHud=v);
                toggle("awareness.food_preview",()->draft.awareness.foodPreview,v->draft.awareness.foodPreview=v);
                toggle("awareness.food_tooltip",()->draft.awareness.foodTooltip,v->draft.awareness.foodTooltip=v);
                var style=draft.awareness.foodStyle;
                info(tr("awareness.food_hunger_style"));
                toggle("awareness.food_custom_hunger",()->style.customHunger,v->style.customHunger=v);
                awarenessColor("awareness.food_hunger_color",style.hungerColor,style.hungerOpacity,v->{
                    style.hungerColor=v&0xffffff;
                    style.hungerOpacity=(v>>>24)/255f;
                    style.customHunger=true;
                });
                foodOpacity("awareness.food_hunger_opacity",style.hungerOpacity,v->style.hungerOpacity=(float)v);
                info(tr("awareness.food_saturation_style"));
                awarenessColor("awareness.food_saturation_color",style.saturationColor,style.currentSaturationOpacity,v->{
                    style.saturationColor=v&0xffffff;
                    style.currentSaturationOpacity=(v>>>24)/255f;
                });
                foodOpacity("awareness.food_saturation_opacity",style.currentSaturationOpacity,v->style.currentSaturationOpacity=(float)v);
                awarenessColor("awareness.food_saturation_preview_color",style.saturationPreviewColor,style.saturationOpacity,v->{
                    style.saturationPreviewColor=v&0xffffff;
                    style.saturationOpacity=(v>>>24)/255f;
                });
                foodOpacity("awareness.food_saturation_preview_opacity",style.saturationOpacity,v->style.saturationOpacity=(float)v);
                info(tr("awareness.food_health_style"));
                toggle("awareness.food_custom_health",()->style.customHealth,v->style.customHealth=v);
                awarenessColor("awareness.food_health_color",style.healthColor,style.healthOpacity,v->{
                    style.healthColor=v&0xffffff;
                    style.healthOpacity=(v>>>24)/255f;
                    style.customHealth=true;
                });
                foodOpacity("awareness.food_health_opacity",style.healthOpacity,v->style.healthOpacity=(float)v);
                action(tr("awareness.food_reset_style"),()->{draft.awareness.foodStyle=new AwarenessSettings.FoodStyle();rebuildWidgets();});
                info(tr("awareness.food_exhaustion"));
            }
            case "themes" -> {
                action(UiText.tr("expertpvp.ui.color_studio_all_appearance_1c32b249"),()->app.openColorStudio(this,dev.expertpvp.appearance.AppearanceTarget.global()));
                action(UiText.tr("expertpvp.ui.color_studio_replay_window_ce373bfa"),()->app.openColorStudio(this,new dev.expertpvp.appearance.AppearanceTarget(dev.expertpvp.appearance.AppearanceTarget.Scope.WINDOW,"replay",null)));
                action(UiText.tr("expertpvp.ui.color_studio_selected_hud_9b876008"),()->app.openColorStudio(this,new dev.expertpvp.appearance.AppearanceTarget(dev.expertpvp.appearance.AppearanceTarget.Scope.WIDGET,"hud."+selectedWidget,null)));
                toggle("liquid_glass",()->draft.liquidGlass,v->draft.liquidGlass=v);
                cycle("theme",draft.theme,ClientConfig.Theme.values(),v->draft.theme=v);
                color("accent",draft.accent,v->draft.accent=v);
                color("secondary_accent",draft.secondaryAccent,v->draft.secondaryAccent=v);
                toggle("shadows",()->draft.shadows,v->draft.shadows=v);
                slider("effect_intensity",draft.effectIntensity,0,1,.05,v->draft.effectIntensity=(float)v);
                info(tr("theme.live"));
            }
            case "profiles" -> {
                nameBox=new GlassTextField(font,left,0,contentWidth,Component.translatable("expertpvp.profile.name"),()->draft);
                nameBox.setMaxLength(48);nameBox.setValue(profileName);nameBox.setResponder(v->profileName=v);
                addRow(nameBox);
                action(tr("profile.save"),this::saveProfile);
                action(tr("profile.export"),()->io(()->app.profiles().export(profileName,draft).toString()));
                action(tr("profile.import"),()->io(()->{
                    draft=app.profiles().importFile(app.config().directory().resolve("imports").resolve(safeName()+".json"));
                    rebuildWidgets();return tr("imported");
                }));
                info(tr("profile.drop"));
                try { for(String name:app.profiles().list()) action(tr("profile.load")+": "+name,()->io(()->{
                    draft=app.profiles().load(name);rebuildWidgets();return tr("loaded")+": "+name;
                })); } catch(Exception ex) { status=ex.getMessage(); }
            }
            case "performance" -> {
                slider("glass_refresh",draft.glassRefreshRate,30,240,10,v->draft.glassRefreshRate=(int)v);
                toggle("smooth_fps",()->draft.smoothFps,v->draft.smoothFps=v);
                slider("refresh_ms",draft.refreshMillis,100,2000,50,v->draft.refreshMillis=(int)v);
                toggle("animations",()->draft.animations,v->draft.animations=v);
                toggle("shadows",()->draft.shadows,v->draft.shadows=v);
                info(tr("render.cpu",String.format(Locale.ROOT,"%.1f",app.hud().averageRenderMicros())));
            }
            case "about" -> {
                info("ExpertPvP "+ExpertPvPClient.version()+" • Fabric • Java 21");
                info("ExpertX_DA • "+tr("about.license"));
                info(tr("about.local"));info(tr("about.no_affiliation"));
                info(tr("about.config")+": config/expertpvp");
                if(!app.config().lastError().isEmpty()) info(app.config().lastError());
            }
        }
        positionRows();
    }
    private void toggleGroup(SettingsGroup group){
        if(expandedGroup==group){
            expandedGroup=null;
            rebuildWidgets();
            return;
        }
        expandedGroup=group;
        selectPage(group,lastPages.getOrDefault(group,group.pages.getFirst()));
    }
    private void selectPage(SettingsGroup group,String page){
        if(!section.equals(page)){
            scroll=0;
            status="";
            opened=System.nanoTime();
        }
        selectedGroup=group;
        section=page;
        lastPages.put(group,page);
        rebuildWidgets();
        if(selectedNav!=null&&!selectedNav.visible){
            int y=selectedNav.getY();
            int visibleY=Math.clamp(y,48,Math.max(48,height-47-selectedNav.getHeight()));
            navScroll+=y-visibleY;
            positionRows();
        }
    }
    private String safeName() throws java.io.IOException {
        if(!profileName.matches("[a-zA-Z0-9_-]{1,48}")) throw new java.io.IOException(tr("profile.bad_name"));return profileName;
    }
    private void saveProfile(){
        io(()->{
            String name=safeName();
            Runnable save=()->io(()->{app.profiles().save(name,draft);rebuildWidgets();return tr("saved");});
            if(app.profiles().list().contains(name))minecraft.setScreen(new GlassConfirmScreen(this,Component.translatable("expertpvp.profile.overwrite",name),save,()->draft));
            else save.run();
            return status;
        });
    }
    @FunctionalInterface private interface IOAction { String run() throws Exception; }
    private void io(IOAction action) { try {status=action.run();}catch(Exception ex){status=tr("error")+": "+ex.getMessage();} }
    private void addRow(AbstractWidget widget) { rows.add(widget);addRenderableWidget(widget); }
    private void action(String label,Runnable action) { addRow(new GlassButton(left,0,contentWidth,24,Component.literal(label),action,()->draft)); }
    private void info(String label) { GlassButton row=new GlassButton(left,0,contentWidth,24,Component.literal(label),()->{},()->draft);row.active=false;addRow(row); }
    private void toggle(String key,BooleanSupplier getter,Consumer<Boolean> setter) {
        addRow(new GlassToggle(left,0,contentWidth,tr(key),getter,setter,()->draft));
    }
    private void slider(String key,double value,double min,double max,double step,DoubleConsumer setter) {
        addRow(new GlassSlider(left,0,contentWidth,tr(key),value,min,max,step,setter,()->draft));
    }
    private <E extends Enum<E>> void cycle(String key,E value,E[] options,Consumer<E> setter) {
        addRow(new GlassDropdown<>(left,0,contentWidth,tr(key),value,options,setter,SettingsScreen::enumText,()->draft));
    }
    private void foodOpacity(String label,float opacity,DoubleConsumer setter){
        slider(label,Math.round(opacity*100),0,100,1,v->setter.accept(v/100));
    }
    private void awarenessColor(String key,int rgb,IntConsumer setter) {
        awarenessColor(key,rgb,1,value->setter.accept(value&0xffffff));
    }
    private void awarenessColor(String key,int rgb,float opacity,IntConsumer setter) {
        var target=dev.expertpvp.appearance.AppearanceTarget.global();
        var token=dev.expertpvp.appearance.AppearanceState.Token.ACCENT1;
        action(tr(key)+"  ·  "+String.format(Locale.ROOT,"#%06X",rgb),()->{
            var original=app.appearance().get();
            var seeded=original.withPatch(target,original.patch(target).color(token,ThemeManager.alpha(0xff000000|rgb,opacity)));
            minecraft.setScreen(new ColorStudioScreen(this,draft,seeded,target,edited->{
                int value=dev.expertpvp.appearance.ThemeEngine.resolve(edited,draft,null,null,null).color(token);
                setter.accept(value);
            },true));
        });
    }
    private void color(String key,int value,IntConsumer setter) {
        EditBox box=new GlassTextField(font,left,0,contentWidth,Component.literal(tr(key)),()->draft);
        box.setMaxLength(7);box.setValue(String.format(Locale.ROOT,"#%06X",value));
        box.setHint(Component.literal(tr(key)+" #RRGGBB"));
        box.setResponder(text->{if(text.matches("#?[0-9a-fA-F]{6}"))setter.accept(Integer.parseInt(text.replace("#",""),16));});
        addRow(box);
    }
    private void positionRows() {
        int total=0;for(var row:rows)total+=row.getHeight()+6;
        int max=Math.max(0,total-(height-96));scroll=Math.clamp(scroll,0,max);
        int position=48-scroll;
        for(var row:rows){row.setY(position);row.visible=position>=47&&position+row.getHeight()<=height-47;position+=row.getHeight()+6;}
        navScroll=Math.clamp(navScroll,0,Math.max(0,navigation.size()*21-(height-96)));
        for(int i=0;i<navigation.size();i++){var row=navigation.get(i);int y=48+i*21-navScroll;row.setY(y);row.visible=y>=47&&y+row.getHeight()<=height-47;}
    }
    @Override public boolean mouseScrolled(double x,double y,double horizontal,double vertical) {
        for(var row:rows)if(row instanceof GlassDropdown<?> dropdown&&dropdown.isOpen())return dropdown.mouseScrolled(x,y,horizontal,vertical);
        if(x<left)navScroll-=(int)(vertical*42);else scroll-=(int)(vertical*40);positionRows();return true;
    }
    @Override public void onFilesDrop(List<Path> files) {
        if(files.size()==1)io(()->{draft=app.profiles().importFile(files.getFirst());rebuildWidgets();return tr("imported");});
    }
    @Override public void render(GuiGraphics g,int mx,int my,float delta) {
        try(var appearance=ThemeManager.scope(draft,"settings",null)){
        g.fillGradient(0,0,width,height,ThemeManager.color(dev.expertpvp.appearance.AppearanceState.Token.BACKGROUND,0xD2080C15),ThemeManager.color(dev.expertpvp.appearance.AppearanceState.Token.BACKGROUND,0xE0131526));
        GlassRenderer.panel(g,5,5,width-10,height-10,draft.theme,1,draft.accent,draft.secondaryAccent,draft.shadows);
        g.fill(0,0,left-7,height,0x5003050B);
        BrandMark.draw(g,8,6,30,1);
        g.pose().pushMatrix();g.pose().translate(43,12);g.pose().scale(1.1f,1.1f);
        g.drawString(font,"ExpertPvP",0,0,ThemeManager.textColor(DesignTokens.TEXT),false);g.pose().popMatrix();
        g.pose().pushMatrix();g.pose().translate(43,25);g.pose().scale(.6f,.6f);g.drawString(font,ExpertPvPClient.version().split("\\+")[0]+"  /  FABRIC",0,0,ThemeManager.textColor(DesignTokens.QUIET),false);g.pose().popMatrix();
        String breadcrumb=selectedGroup.label()+" › "+tr("section."+section);
        g.drawString(font,font.plainSubstrByWidth(breadcrumb,width-left-14),left,17,ThemeManager.textColor(DesignTokens.TEXT),false);
        g.fill(left,33,width-14,34,0xFF222B3C);
        if(selectedNav!=null&&selectedNav.visible){
            float y=navPosition.update(selectedNav.getY(),System.nanoTime(),DesignTokens.TAB,ThemeManager.animate(draft));
            g.enableScissor(4,46,left-7,height-46);
            try{
                GlassRenderer.rounded(g,selectedNav.getX()-3,(int)y-1,selectedNav.getWidth()+6,selectedNav.getHeight()+2,5,0x33000000|draft.accent);
                g.fill(selectedNav.getX()-5,(int)y+4,selectedNav.getX()-3,(int)y+selectedNav.getHeight()-4,0xff000000|draft.accent);
            }finally{g.disableScissor();}
        }
        float fade=ThemeManager.animate(draft)?AnimationEngine.easeOut((System.nanoTime()-opened)/230_000_000f):1;
        rows.forEach(row->row.setAlpha(fade));
        super.render(g,mx,my,delta);
        for(var item:groupButtons.entrySet()){
            var heading=item.getValue();
            if(heading.visible)g.drawString(font,item.getKey()==expandedGroup?"▾":"›",
                heading.getX()+heading.getWidth()-13,heading.getY()+6,ThemeManager.textColor(DesignTokens.SECONDARY),false);
        }
        renderPreview(g);
        boolean popup=false;
        for(var row:rows)if(row.visible&&row instanceof GlassDropdown<?> dropdown){dropdown.renderPopup(g,mx,my);popup|=dropdown.isOpen();}
        if(!popup){
            String hovered=null;
            for(var row:rows)if(row.visible&&row.isMouseOver(mx,my))hovered=row.getMessage().getString();
            tooltip.render(g,font,hovered,mx,my,draft);
        }
        if(!status.isBlank())g.drawString(font,font.plainSubstrByWidth(status,width-22),12,height-43,0xFFE8B3E4,false);

        }
    }
    private void renderPreview(GuiGraphics g){
        int x=left+contentWidth+10,w=width-x-12;if(w<84)return;
        GlassRenderer.rounded(g,x,48,w,112,8,0x251C2E48);
        if(section.equals("about")){
            BrandMark.draw(g,x+(w-92)/2f,55,92,1);return;
        }
        g.pose().pushMatrix();g.pose().translate(x+8,57);g.pose().scale(.72f,.72f);g.drawString(font,tr("preview"),0,0,ThemeManager.textColor(DesignTokens.SECONDARY),false);g.pose().popMatrix();
        if(section.equals("nutrition")){
            renderNutritionPreview(g,x,w);
            return;
        }
        var e=app.hud().registry.get("crosshair");
        g.hLine(x+8,x+w-8,106,0x202D7898);g.vLine(x+w/2,74,149,0x202D7898);
        g.pose().pushMatrix();g.pose().translate(x+(w-e.width(draft,app.state()))/2f,106-e.height(draft,app.state())/2f);
        e.render(new dev.expertpvp.hud.HudElement.Context(g,minecraft,draft,draft.widgets.get("crosshair"),app.state(),app.keys(),true,.016,draft.widgets.get("crosshair").opacity));g.pose().popMatrix();
    }
    private void renderNutritionPreview(GuiGraphics g,int x,int w){
        int barX=x+8,barY=107,barWidth=w-16;
        int healthColor;
        try(var scope=ThemeManager.scope(draft,"hud","hud.health")){
            healthColor=ThemeManager.color(dev.expertpvp.appearance.AppearanceState.Token.HEALTH,0xff000000|draft.secondaryAccent);
        }
        g.pose().pushMatrix();
        float scale=Math.min(1,(w-16)/81f);
        g.pose().translate(x+(w-81*scale)/2f,78);
        g.pose().scale(scale,scale);
        NutritionHud.renderSettingsSample(g,0,81,draft);
        g.pose().popMatrix();
        g.nextStratum();
        g.drawString(font,"HP",barX,barY-12,ThemeManager.textColor(DesignTokens.SECONDARY),false);
        GlassRenderer.rounded(g,barX,barY,barWidth,5,2,0xff242a3a);
        int current=barWidth/3;
        g.fill(barX,barY,barX+current,barY+5,healthColor);
        if(draft.awareness.foodHud&&draft.awareness.foodPreview){
            var style=draft.awareness.foodStyle;
            int tint=style.healthPreview(healthColor);
            if((tint>>>24)>0)g.fill(barX+current,barY,barX+barWidth*2/3,barY+5,tint);
        }
    }
    @Override public void onClose() { minecraft.setScreen(parent); }
    @Override public boolean isPauseScreen() { return false; }
}
