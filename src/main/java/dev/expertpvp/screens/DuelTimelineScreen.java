package dev.expertpvp.screens;

import dev.expertpvp.visual.ThemeManager;

import dev.expertpvp.core.ExpertPvPClient;
import dev.expertpvp.duel.*;
import dev.expertpvp.visual.*;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.input.*;
import net.minecraft.client.gui.screens.Screen;
import java.util.*;
import java.util.function.Consumer;
import org.lwjgl.glfw.GLFW;
import static dev.expertpvp.duel.DuelEvent.*;

public final class DuelTimelineScreen extends DuelScreen {
    private enum Filter { ALL, CANDIDATES, MARKED, NEAR_MARKERS, MATCHES }
    private record Edit(long id,Role before,Role after,String oldPattern,String newPattern,ServerDuelProfile.Match oldMatch,ServerDuelProfile.Match newMatch){ }
    private final DuelRecording data;
    private final Consumer<List<ServerDuelProfile.Rule>> accept;
    private final Deque<List<Edit>> undo=new ArrayDeque<>(),redo=new ArrayDeque<>();
    private final List<GlassDropdown<Role>> pickers=new ArrayList<>();
    private List<DuelRecording.Row> visible=List.of();
    private ServerDuelProfile template;
    private DuelReplay.Result replay=new DuelReplay.Result(0,0,Set.of(),Map.of());
    private Filter filter=Filter.ALL;
    private int first,listWidth,listBottom,rowHeight;
    private long selected=-1;
    private boolean wide;
    private boolean initialLayout=true;
    private GlassDropdown<Filter> filterPicker;
    private EditBox patternBox;
    private ServerDuelProfile.Match inspectedMatch;
    private String previewError="";
    public DuelTimelineScreen(DuelStudioScreen parent,ExpertPvPClient app,DuelRecording data,Consumer<List<ServerDuelProfile.Rule>> accept){
        super(parent,app,"duel.timeline");this.data=data;this.accept=accept;
        var current=parent.selectedProfile();
        template=current!=null&&current.addresses.stream().anyMatch(a->ServerAddressMatcher.score(a,data.server)>=0)?current:new ServerDuelProfile();
        if(!data.rows.isEmpty()){
            var best=data.rows.stream().filter(r->r.suggestion==Role.MATCH_ACCEPTED).findFirst()
                    .or(()->data.rows.stream().filter(r->r.suggestion==Role.MATCH_START).findFirst())
                    .orElseGet(()->data.rows.stream().filter(r->r.source!=Source.MARKER).findFirst().orElse(data.rows.getFirst()));
            selected=best.id;
            if(data.rows.stream().anyMatch(r->r.suggestion!=Role.NONE))filter=Filter.CANDIDATES;
        }
    }
    public DuelRecording recording(){return data;}
    private DuelRecording.Row selected(){return data.rows.stream().filter(r->r.id==selected).findFirst().orElse(null);}
    private void recompute(){
        try{replay=DuelReplay.run(template,data);previewError="";}
        catch(Exception ex){previewError=tr("duel.error",ex.getMessage());}
    }
    private boolean patternMatches(DuelRecording.Row row){
        var current=selected();if(current==null)return false;
        try{return row.source==current.source&&row.change==current.change&&new DuelText.Matcher(current.pattern,current.match==ServerDuelProfile.Match.TEMPLATE)
                .matches(row.text,data.self,current.match==ServerDuelProfile.Match.EXACT);}
        catch(Exception ex){return false;}
    }
    @Override protected void init(){
        form.clear();pickers.clear();patternBox=null;wide=width>=600;rowHeight=wide?47:38;listWidth=wide?width-270:width-24;listBottom=height-64;
        recompute();
        long[] markers=data.rows.stream().filter(r->r.source==Source.MARKER).mapToLong(r->r.millis).sorted().toArray();
        visible=data.rows.stream().filter(r->switch(filter){
            case ALL->true;case CANDIDATES->r.suggestion!=Role.NONE||r.source==Source.MARKER;
            case MARKED->r.role!=Role.NONE;case NEAR_MARKERS->nearMarker(r.millis,markers);case MATCHES->patternMatches(r);
        }).toList();
        int count=Math.max(1,(listBottom-94)/rowHeight);
        if(initialLayout){for(int i=0;i<visible.size();i++)if(visible.get(i).id==selected)first=Math.max(0,i-1);initialLayout=false;}
        first=Math.clamp(first,0,Math.max(0,visible.size()-count));
        filterPicker=addRenderableWidget(new GlassDropdown<>(12,59,112,"",filter,Filter.values(),value->{
            filter=value;first=0;rebuildWidgets();
        },value->tr("duel.filter."+value.name().toLowerCase(Locale.ROOT)),app.config()::get));
        button(130,59,Math.min(145,width-278),24,tr("duel.suggestions"),this::suggestions);
        button(width-126,59,54,24,tr("undo"),()->history(false)).active=!undo.isEmpty();
        button(width-66,59,54,24,tr("redo"),()->history(true)).active=!redo.isEmpty();
        for(int i=0;i<count&&first+i<visible.size();i++){
            var row=visible.get(first+i);int y=94+i*rowHeight;
            if(row.source==Source.MARKER)continue;
            var picker=addRenderableWidget(new GlassDropdown<>(12+listWidth-116,y+(wide?12:6),112,"",row.role,Role.values(),role->assign(row,role),
                    role->label("role",role),app.config()::get));
            picker.context(tr("duel.role.for",row.text));pickers.add(picker);
        }
        footer();
        int usable=0;try{usable=data.selectedRules().size();}catch(Exception ex){status=tr("duel.error",ex.getMessage());}
        var apply=button(width-184,height-32,172,22,tr("duel.timeline.use",usable),()->{
            try{
                var rules=data.selectedRules();
                if(rules.isEmpty()){status=tr("duel.timeline.no_rules");return;}
                accept.accept(rules);app.duelWorkspace().saveRecording(data);app.recorder().last(data);minecraft.setScreen(parent);
            }catch(Exception ex){status=tr("duel.error",ex.getMessage());}
        });apply.active=data.rows.stream().anyMatch(r->r.role!=Role.NONE&&r.source!=Source.MARKER);
        var current=selected();
        if(current!=null&&current.source!=Source.MARKER){
            if(wide){
                formX=width-246;formWidth=232;formTop=94;
                var original=field(tr("duel.original"),current.text,256,v->{});original.setEditable(false);
                patternBox=field(tr("duel.pattern"),current.pattern,256,v->{});
                inspectedMatch=current.match;
                choice(tr("duel.match"),current.match,ServerDuelProfile.Match.values(),v->inspectedMatch=v,"match");
                info(label("source",current.source)+" · "+label("change",current.change));
                action(tr("duel.pattern.apply"),()->applyPattern(current));
                action(tr("duel.pattern.show_matches"),()->{filter=Filter.MATCHES;first=0;rebuildWidgets();});
                long matching=data.rows.stream().filter(this::patternMatches).count();
                info(tr("duel.rule.matches",matching));
                if(matching>1&&current.role!=Role.NONE)action(tr("duel.pattern.label_matches"),()->{
                    var edits=new ArrayList<Edit>();
                    for(var candidate:data.rows)if(patternMatches(candidate))
                        edits.add(new Edit(candidate.id,candidate.role,current.role,candidate.pattern,current.pattern,candidate.match,current.match));
                    change(edits);rebuildWidgets();
                });
                info(tr("duel.reason."+replay.reasons().getOrDefault(current.id,"no_match")));
                info(tr("duel.pattern.tokens"));
                positionForm();
            }else button(12,height-66,Math.min(135,width/2-20),20,tr("duel.pattern.refine"),()->{
                var p=new ServerDuelProfile.Rule(current.source,current.role==Role.NONE?Role.MATCH_START:current.role,current.pattern,current.match);
                p.change=current.change;
                minecraft.setScreen(new DuelRuleScreen(this,app,p,template,rule->{
                    change(List.of(new Edit(current.id,current.role,rule.role,current.pattern,rule.pattern,current.match,rule.match)));rebuildWidgets();
                },()->{},true));
            });
        }
    }
    private static boolean nearMarker(long time,long[] markers){
        int at=Arrays.binarySearch(markers,time);if(at>=0)return true;at=-at-1;
        return at<markers.length&&markers[at]-time<=2000||at>0&&time-markers[at-1]<=2000;
    }
    private void applyPattern(DuelRecording.Row current){
        try{
            new DuelText.Matcher(patternBox.getValue(),inspectedMatch==ServerDuelProfile.Match.TEMPLATE);
            change(List.of(new Edit(current.id,current.role,current.role,current.pattern,patternBox.getValue(),current.match,inspectedMatch)));
            rebuildWidgets();
        }catch(Exception ex){status=tr("duel.error",ex.getMessage());}
    }
    public void assign(DuelRecording.Row row,Role role){
        String pattern=row.pattern;
        boolean automatic=pattern.equals(DuelText.suggestedPattern(row.text,data.self,row.role==Role.NONE?row.suggestion:row.role));
        if(automatic)pattern=DuelText.suggestedPattern(row.text,data.self,role);
        var mode=automatic?(pattern.contains("{self}")||pattern.contains("{number}")?ServerDuelProfile.Match.TEMPLATE:ServerDuelProfile.Match.EXACT):row.match;
        selected=row.id;change(List.of(new Edit(row.id,row.role,role,row.pattern,pattern,row.match,mode)));rebuildWidgets();
    }
    private void suggestions(){
        var edits=new ArrayList<Edit>();
        for(var row:data.rows)if(row.role==Role.NONE&&row.suggestion!=Role.NONE)
            edits.add(new Edit(row.id,row.role,row.suggestion,row.pattern,DuelText.suggestedPattern(row.text,data.self,row.suggestion),row.match,row.match));
        if(edits.isEmpty()){status=tr("duel.suggestions.none");return;}
        change(edits);rebuildWidgets();status=tr("duel.suggestions.applied",edits.size());
    }
    private void change(List<Edit> edits){
        if(edits.isEmpty())return;
        apply(edits,false);undo.addLast(edits);while(undo.size()>80)undo.removeFirst();redo.clear();
    }
    private void apply(List<Edit> edits,boolean reverse){
        for(Edit edit:edits)for(var row:data.rows)if(row.id==edit.id){
            row.role=reverse?edit.before:edit.after;row.pattern=reverse?edit.oldPattern:edit.newPattern;row.match=reverse?edit.oldMatch:edit.newMatch;break;
        }
    }
    private void history(boolean forward){
        var source=forward?redo:undo;if(source.isEmpty())return;
        var edits=source.removeLast();apply(edits,!forward);(forward?undo:redo).addLast(edits);rebuildWidgets();
    }
    @Override public boolean mouseClicked(MouseButtonEvent event,boolean twice){
        if(filterPicker!=null&&filterPicker.isOpen()&&filterPicker.mouseClicked(event,twice))return true;
        for(var picker:pickers)if(picker.isOpen()&&picker.mouseClicked(event,twice))return true;
        if(super.mouseClicked(event,twice))return true;
        if(event.x()>=12&&event.x()<12+listWidth&&event.y()>=94&&event.y()<listBottom){
            int index=first+(int)((event.y()-94)/rowHeight);
            if(index<visible.size()){selected=visible.get(index).id;rebuildWidgets();return true;}
        }
        return false;
    }
    @Override public boolean mouseScrolled(double x,double y,double h,double v){
        if(filterPicker!=null&&filterPicker.isOpen())return filterPicker.mouseScrolled(x,y,h,v);
        for(var picker:pickers)if(picker.isOpen())return picker.mouseScrolled(x,y,h,v);
        if(wide&&x>width-250)return super.mouseScrolled(x,y,h,v);
        first-=(int)v;rebuildWidgets();return true;
    }
    @Override public boolean keyPressed(KeyEvent event){
        if(!(getFocused() instanceof EditBox)){
            if(event.hasControlDown()&&event.key()==GLFW.GLFW_KEY_Z){history(event.hasShiftDown());return true;}
            if(event.hasControlDown()&&event.key()==GLFW.GLFW_KEY_Y){history(true);return true;}
        }
        return super.keyPressed(event);
    }
    @Override public void render(GuiGraphics g,int mx,int my,float delta){
        try(var appearance=ThemeManager.scope(app.config().get(),"duel_studio",null)){
        backdrop(g,data.server+" · "+tr("duel.timeline.subtitle"));
        if(wide)g.fill(width-255,94,width-254,height-47,0x402D7290);
        if(visible.isEmpty())small(g,tr(data.rows.isEmpty()?"duel.timeline.empty":"duel.timeline.filtered"),18,104,listWidth-12,ThemeManager.textColor(DesignTokens.SECONDARY),.88f);
        int count=Math.max(1,(listBottom-94)/rowHeight);
        for(int i=0;i<count&&first+i<visible.size();i++){
            var row=visible.get(first+i);int y=94+i*rowHeight;
            int color=row.id==selected?0x403C9DBD:row.role!=Role.NONE?0x23356472:0x171A2B40;
            GlassRenderer.rounded(g,12,y,listWidth,rowHeight-3,5,color);
            if(replay.triggers().contains(row.id))g.fill(12,y+5,14,y+rowHeight-8,0xFF80DEFF);
            String time=String.format(Locale.ROOT,"%02d:%02d.%01d",row.millis/60000,row.millis/1000%60,row.millis/100%10);
            String source=row.source==Source.MARKER?tr("duel.marker"):label("source",row.source);
            if(row.change==Change.DISAPPEARED)source=label("change",row.change)+" · "+source;
            small(g,time+"  "+source+(row.count>1?"  ×"+row.count:""),19,y+5,listWidth-126,ThemeManager.textColor(DesignTokens.SECONDARY),.7f);
            String hint=row.role==Role.NONE&&row.suggestion!=Role.NONE?" · "+tr("duel.suggested",label("role",row.suggestion)):"";
            small(g,row.text+hint,19,y+18,listWidth-129,ThemeManager.textColor(DesignTokens.TEXT),.85f);
            if(row.role==Role.NONE&&!hint.isEmpty())small(g,tr("duel.suggested",label("role",row.suggestion)),19,y+31,listWidth-129,0xFF8FC7D8,.7f);
        }
        String summary=previewError.isEmpty()?tr("duel.replay.summary",replay.matches(),replay.rounds()):previewError;
        small(g,summary,wide?12:width/2,height-55,wide?width-24:width/2-12,ThemeManager.textColor(DesignTokens.SECONDARY),.74f);
        var current=selected();
        if(wide&&current!=null&&current.source==Source.MARKER)
            g.drawWordWrap(font,net.minecraft.network.chat.Component.translatable("expertpvp.duel.marker.hint"),width-242,104,224,ThemeManager.textColor(DesignTokens.SECONDARY));
        controls(g,mx,my,delta);popups(g,mx,my);for(var picker:pickers)picker.renderPopup(g,mx,my);
        if(filterPicker!=null)filterPicker.renderPopup(g,mx,my);
        if(!status.isBlank())small(g,status,12,height-43,width-24,0xFFFFC5DA,.76f);

        }
    }
    @Override public void onClose(){app.duelWorkspace().saveRecording(data);app.recorder().last(data);super.onClose();}
}
