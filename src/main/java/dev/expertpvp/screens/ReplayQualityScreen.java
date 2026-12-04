package dev.expertpvp.screens;

import dev.expertpvp.i18n.UiText;
import dev.expertpvp.core.ExpertPvPClient;
import dev.expertpvp.visual.*;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import java.util.*;

/** Human-readable limitations; raw diagnostic codes stay available to the automated evidence API. */
public final class ReplayQualityScreen extends Screen {
    private final Screen parent;private final ExpertPvPClient app;private final List<String> messages;
    public ReplayQualityScreen(Screen parent,ExpertPvPClient app,List<String> flags){super(Component.literal(UiText.tr("expertpvp.ui.playback_quality_046c373f")));this.parent=parent;this.app=app;var lines=new LinkedHashSet<String>();for(String flag:flags){
        if(flag.contains("HELD_NATIVE_ATLAS"))lines.add(UiText.tr("expertpvp.ui.animated_atlas_textures_are_frozen_for_this_viewing__163b00f2"));
        else if(flag.contains("CAMERA"))lines.add(UiText.tr("expertpvp.ui.eye_positions_and_rotations_come_from_the_recording__936c949c"));
        else if(flag.contains("SKIN"))lines.add(UiText.tr("expertpvp.ui.skin_unavailable_using_the_default_minecraft_model_b4693847"));
        else if(flag.contains("LIGHT")||flag.contains("BIOME"))lines.add(UiText.tr("expertpvp.ui.some_lighting_or_world_colors_are_approximate_7e9ed211"));
        else if(flag.contains("RESOURCE")||flag.contains("PACK"))lines.add(UiText.tr("expertpvp.ui.some_recording_resources_are_unavailable_in_this_cli_db8f0640"));
        else if(flag.contains("ANIMATION")||flag.contains("PHASE")||flag.contains("SPATIAL"))lines.add(UiText.tr("expertpvp.ui.some_movements_or_animations_lack_source_data_60cb6f16"));
        else if(flag.contains("PENDING")||flag.contains("BUDGET")||flag.contains("TRUNCATED")||flag.contains("CAPPED"))lines.add(UiText.tr("expertpvp.ui.the_scene_is_loading_or_has_reached_a_complexity_lim_1cc8cd12"));
        else if(flag.contains("UNKNOWN")||flag.contains("GAP")||flag.contains("PARTIAL"))lines.add(UiText.tr("expertpvp.ui.some_world_data_or_events_were_not_recorded_9bf57929"));
        else if(flag.contains("UNSUPPORTED")||flag.contains("APPROXIMATE")||flag.contains("FALLBACK"))lines.add(UiText.tr("expertpvp.ui.some_objects_or_effects_use_simplified_rendering_29cf8c80"));
    }if(lines.isEmpty())lines.add(UiText.tr("expertpvp.ui.no_limitations_detected_for_the_current_scene_901f6c28"));messages=List.copyOf(lines);}
    @Override protected void init(){addRenderableWidget(Button.builder(Component.literal(UiText.tr("expertpvp.ui.back_1a9fb1f3")),button->onClose()).bounds(width/2-50,height-34,100,20).build());}
    @Override public void render(GuiGraphics gui,int x,int y,float partial){try(var scope=ThemeManager.scope(app.config().get(),"replay",null)){gui.fill(0,0,width,height,ThemeManager.color(dev.expertpvp.appearance.AppearanceState.Token.BACKGROUND,0xFF080E19));gui.drawCenteredString(font,title,width/2,20,ThemeManager.textColor(0xFFF0F1FA));int line=52;for(String message:messages){for(var part:font.split(Component.literal(message),Math.max(32,width-40))){gui.drawString(font,part,20,line,ThemeManager.textColor(0xFFBDD6E8),false);line+=12;}line+=8;}super.render(gui,x,y,partial);}}
    @Override public void tick(){if(parent instanceof ReplayPlayerScreen player){player.tick();if(player.closed())minecraft.setScreen(null);}}
    @Override public void onClose(){minecraft.setScreen(parent instanceof ReplayPlayerScreen player&&player.closed()?null:parent);}@Override public boolean isPauseScreen(){return false;}
}
