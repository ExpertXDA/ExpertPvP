package dev.expertpvp.test;

import dev.expertpvp.analytics.AnalyticsModel.*;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import java.util.*;
import java.util.function.*;

/** Actual-data test UI. Actions delegate to production services supplied by the acceptance harness. */
public final class ReplayP3EvidenceScreen extends Screen {
    public record Rect(int x,int y,int width,int height){public double centerX(){return x+width/2d;}public double centerY(){return y+height/2d;}}
    private static final int PAGE=6;
    private final MatchSummary summary;
    private final Supplier<List<KeyMoment>> moments;
    private final Supplier<Map<String,String>> statuses;
    private final Consumer<KeyMoment> activate;
    private final BiConsumer<KeyMoment,String> addNote;
    private final Consumer<UUID> deleteNote;
    private final Map<UUID,Button> markerButtons=new LinkedHashMap<>();
    private Map<String,String> status=Map.of();
    private EditBox note;
    private Button add,remove;
    private KeyMoment selected;
    private String error="";
    private int page,activations;
    private String dataset="QA diagnostic · реальные DTO/кнопки · финальный Combat Review относится к P6";
    private boolean syntheticData;
    public ReplayP3EvidenceScreen(MatchSummary summary,Supplier<List<KeyMoment>> moments,Supplier<Map<String,String>> statuses,
                                  Consumer<KeyMoment> activate,BiConsumer<KeyMoment,String> addNote,Consumer<UUID> deleteNote){
        super(Component.literal("ExpertPvP · P3 · фактические наблюдения"));this.summary=summary;this.moments=Objects.requireNonNull(moments);this.statuses=Objects.requireNonNull(statuses);this.activate=Objects.requireNonNull(activate);this.addNote=Objects.requireNonNull(addNote);this.deleteNote=Objects.requireNonNull(deleteNote);
    }
    @Override protected void init(){refresh();}
    public void refresh(){
        String entered=note==null?"":note.getValue();clearWidgets();markerButtons.clear();status=Collections.unmodifiableMap(new LinkedHashMap<>(statuses.get()));List<KeyMoment> all=List.copyOf(moments.get());
        page=Math.clamp(page,0,Math.max(0,(all.size()-1)/PAGE));int x=Math.max(12,width/2),w=Math.max(80,width-x-12),top=80;
        for(int n=page*PAGE;n<Math.min(all.size(),(page+1)*PAGE);n++){
            KeyMoment marker=all.get(n);String text=String.format(Locale.ROOT,"%.3fs · %s",marker.stamp().timeUs()/1e6,marker.kind());
            Button button=addRenderableWidget(Button.builder(Component.literal(text),ignored->{selected=marker;invoke(()->{activate.accept(marker);activations++;});}).bounds(x,top+(n%PAGE)*22,w,20).build());markerButtons.put(marker.eventId(),button);
        }
        addRenderableWidget(Button.builder(Component.literal("←"),ignored->{page--;refresh();}).bounds(x,top+PAGE*22,w/2-2,18).build());
        addRenderableWidget(Button.builder(Component.literal("→"),ignored->{page++;refresh();}).bounds(x+w/2+2,top+PAGE*22,w/2-2,18).build());
        note=addRenderableWidget(new EditBox(font,x,top+PAGE*22+24,w,18,Component.literal("Ручная метка")));note.setMaxLength(256);note.setValue(entered);
        add=addRenderableWidget(Button.builder(Component.literal("Добавить метку"),ignored->{if(selected==null){error="Сначала выбери фактическое событие";return;}invoke(()->addNote.accept(selected,note.getValue()));refresh();}).bounds(x,top+PAGE*22+46,w/2-2,20).build());
        remove=addRenderableWidget(Button.builder(Component.literal("Удалить метку"),ignored->{if(selected==null||selected.kind()!=MomentKind.MANUAL){error="Удалять можно только ручную метку";return;}UUID id=selected.eventId();invoke(()->deleteNote.accept(id));selected=null;refresh();}).bounds(x+w/2+2,top+PAGE*22+46,w/2-2,20).build());
    }
    private void invoke(Runnable task){error="";try{task.run();}catch(Throwable failure){error=failure.toString();}}
    public void showMarker(UUID id){var all=moments.get();for(int n=0;n<all.size();n++)if(all.get(n).eventId().equals(id)){page=n/PAGE;refresh();return;}throw new IllegalArgumentException("Missing actual marker "+id);}
    private static Rect rect(Button button){return new Rect(button.getX(),button.getY(),button.getWidth(),button.getHeight());}
    public Rect markerRect(UUID id){return rect(Objects.requireNonNull(markerButtons.get(id),"Marker is not on the visible page"));}
    public Rect addRect(){return rect(add);}public Rect deleteRect(){return rect(remove);}
    public Rect noteRect(){return new Rect(note.getX(),note.getY(),note.getWidth(),note.getHeight());}
    public void noteText(String value){note.setValue(value);}public String error(){return error;}public int activations(){return activations;}public KeyMoment selected(){return selected;}
    public void datasetLabel(String label){Objects.requireNonNull(label);if(label.length()>256)throw new IllegalArgumentException("Dataset label cap");dataset=label;syntheticData=label.startsWith("QA SYNTHETIC");}
    @Override public void render(GuiGraphics gui,int mouseX,int mouseY,float partialTick){
        gui.fill(0,0,width,height,0xFF0C1623);gui.drawString(font,syntheticData?Component.literal("ExpertPvP · P3 · QA SYNTHETIC INPUT"):title,12,10,0xFFE7F2FA,false);
        gui.drawString(font,font.plainSubstrByWidth(dataset,width-24),12,27,0xFFFFCE8E,false);
        int y=47;for(var entry:status.entrySet()){if(y>71)break;gui.drawString(font,font.plainSubstrByWidth(entry.getKey()+": "+entry.getValue(),width-24),12,y,0xFFB1C8DB,false);y+=12;}
        int leftWidth=Math.max(40,width/2-24);y=83;
        if(summary==null){gui.drawString(font,"Analytics OFF",12,y,0xFFFFCE8E,false);gui.drawString(font,"Только навигационные отметки записи",12,y+15,0xFFB1C8DB,false);}
        else{gui.drawString(font,"Сводка: "+summary.metricVersion()+(summary.partial()?" · PARTIAL":""),12,y,0xFFE7F2FA,false);y+=17;
            for(String id:List.of("attack_attempts","swing_observed","confirmed_hits","probable_hits","unknown_attempts","accuracy_percent","cps_left_mean","self_hp_min","ping_mean")){
                var metric=summary.metrics().get(id);if(metric==null)continue;String value=metric.value()==null?"N/A":String.format(Locale.ROOT,"%.2f",metric.value());gui.drawString(font,font.plainSubstrByWidth(id+" = "+value+" · "+metric.quality(),leftWidth),12,y,0xFFBDD6E8,false);y+=14;
            }
        }
        if(selected!=null){y=Math.max(236,y+9);gui.drawString(font,font.plainSubstrByWidth(selected.kind()+" · "+selected.quality(),leftWidth),12,y,0xFFFFD18E,false);gui.drawString(font,"t="+selected.stamp().timeUs()+"us  seq="+selected.stamp().eventSeq(),12,y+14,0xFFD2E7F5,false);gui.drawString(font,font.plainSubstrByWidth(selected.numbers().toString(),leftWidth),12,y+28,0xFFBDD6E8,false);}
        if(!error.isBlank())gui.drawString(font,font.plainSubstrByWidth(error,width-24),12,height-17,0xFFFF7777,false);
        super.render(gui,mouseX,mouseY,partialTick);
    }
    @Override public boolean isPauseScreen(){return false;}
    @Override public boolean isInGameUi(){return true;}
    @Override public void onClose(){minecraft.setScreen(null);}
}
