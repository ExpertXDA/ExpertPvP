package dev.expertpvp.screens;

import dev.expertpvp.analytics.AnalyticsModel.*;
import dev.expertpvp.analytics.MetricDefinitions;
import dev.expertpvp.analytics.ParticipantLatency;
import dev.expertpvp.analytics.ParticipantLatency.*;
import dev.expertpvp.config.ClientConfig;
import dev.expertpvp.i18n.UiText;
import dev.expertpvp.review.ReviewText;
import dev.expertpvp.visual.GlassRenderer;
import dev.expertpvp.visual.ThemeManager;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import java.util.*;
import java.util.function.Consumer;

/** Shared match clock, measured points and explicit gaps. Selecting a spike uses its original stamp. */
final class LatencyReviewScreen extends Screen {
    private static final int OWN=0xff68deff, OTHER=0xffff83c4, MUTED=0xffaabbd1;
    private static final byte CONNECTED=1, SPIKE=2, SPARSE=3;
    private final Screen parent;
    private final ClientConfig config;
    private final SummaryView summary;
    private final boolean imported;
    private final MetricDefinitions rules;
    private final List<Series> peers;
    private final Series self;
    private final Consumer<KeyMoment> replay;
    private final Map<Long,RoundSummary> rounds=new LinkedHashMap<>();
    private GlassDropdown<Long> range;
    private long round;
    private int peer, left, right, top, bottom;
    private long ceiling, pingStep;
    private boolean includeSelf=true,includePeer=true;
    private Plot ownPlot,peerPlot;
    private int hoverX=-1;
    private List<FormattedCharSequence> hoverLabels=List.of();

    private record Plot(Series series,Metrics metrics,int[] x,int[] y,byte[] marks,int color) { }

    LatencyReviewScreen(Screen parent,ClientConfig config,SummaryView summary,boolean imported,Consumer<KeyMoment> replay) {
        super(Component.translatable("expertpvp.latency.title"));
        this.parent=parent;
        this.config=config;
        this.summary=summary;
        this.imported=imported;
        this.rules=summary.latencyRules();
        this.replay=replay;
        var source=summary.latency();
        this.self=source.stream().filter(s->s.id().equals(summary.selfId())).findFirst().orElse(null);
        this.peers=source.stream().filter(s->!s.id().equals(summary.selfId())).toList();
        summary.rounds().forEach(r->rounds.put(r.roundId(),r));
    }

    @Override protected void init() {
        clearWidgets();
        left=46;right=width-20;top=62;bottom=Math.max(top+28,height-124);
        int rangeWidth=Math.min(142,Math.max(92,width/4));
        int rangeX=width-12-rangeWidth;
        Long[] options=new Long[rounds.size()+1];
        options[0]=0L;
        int index=1;
        for(long id:rounds.keySet())options[index++]=id;
        range=addRenderableWidget(new GlassDropdown<>(rangeX,22,rangeWidth,"",round,options,id->{
            round=id;
            updatePlots();
        },this::rangeLabel,()->config));
        range.active=options.length>1;
        int count=(self!=null?1:0)+(peers.isEmpty()?0:1)+(peers.size()>1?1:0);
        int available=rangeX-18;
        int slot=available/Math.max(1,count), x=12;
        if(self!=null){
            button(x,25,slot-5,(includeSelf?"● ":"○ ")+I18n.get("expertpvp.latency.you"),()->{includeSelf=!includeSelf;init();});
            x+=slot;
        }
        if(!peers.isEmpty()){
            String label=(includePeer?"● ":"○ ")+name(peers.get(peer));
            button(x,25,slot-5,font.plainSubstrByWidth(label,slot-13),()->{includePeer=!includePeer;init();});
            x+=slot;
        }
        if(peers.size()>1) {
            var selected=peers.get(peer);
            button(x,25,slot-5,font.plainSubstrByWidth(name(selected),slot-22)+" ›",()->{
                peer=(peer+1)%peers.size();
                init();
            });
        }
        button(width/2-44,height-25,88,I18n.get("gui.back"),this::onClose);
        updatePlots();
    }

    private String rangeLabel(long id){
        return id==0?I18n.get("expertpvp.ui.entire_match_ff63eb3f"):I18n.get("expertpvp.latency.round",id);
    }

    private void updatePlots(){
        var selectedRound=rounds.get(round);
        var own=ParticipantLatency.forRound(self,selectedRound);
        var other=ParticipantLatency.forRound(peers.isEmpty()?null:peers.get(peer),selectedRound);
        ceiling=100;
        if(own!=null)for(var point:own.points())ceiling=Math.max(ceiling,point.ms());
        if(other!=null)for(var point:other.points())ceiling=Math.max(ceiling,point.ms());
        pingStep=step(ceiling/4d);
        ceiling=((ceiling+pingStep-1)/pingStep)*pingStep;
        ownPlot=plot(own,OWN);
        peerPlot=plot(other,OTHER);
        hoverX=-1;
    }

    private static long step(double raw){
        long magnitude=1;
        while(raw>10*magnitude)magnitude*=10;
        if(raw<=magnitude)return magnitude;
        if(raw<=2*magnitude)return 2*magnitude;
        if(raw<=5*magnitude)return 5*magnitude;
        return 10*magnitude;
    }

    private void button(int x,int y,int width,String label,Runnable click) {
        addRenderableWidget(new GlassButton(x,y,width,19,Component.literal(label),click,()->config));
    }

    private String name(Series s) {
        String name=s.id().equals(summary.selfId())?I18n.get("expertpvp.latency.you"):s.name().isBlank()?s.id().toString().substring(0,8):s.name();
        return (imported?UiText.tr("expertpvp.ui.imported_untrusted_label_8009a38d")+" · ":"")+name;
    }

    private long startUs(){return round==0?summary.start().timeUs():rounds.get(round).startUs();}
    private long duration(){return Math.max(1,(round==0?summary.end().timeUs():rounds.get(round).endUs())-startUs());}

    private Plot plot(Series series,int color) {
        if(series==null||series.points().isEmpty())return null;
        var points=series.points();
        int size=points.size();
        int[] xs=new int[size],ys=new int[size];
        byte[] marks=new byte[size];
        for(int i=0;i<size;i++) {
            var p=points.get(i);
            xs[i]=left+Math.round((right-left)*Math.clamp((p.stamp().timeUs()-startUs())/(float)duration(),0,1));
            ys[i]=bottom-Math.round((bottom-top)*p.ms()/(float)ceiling);
            if(i>0){
                var previous=points.get(i-1);
                if(ParticipantLatency.adjacent(previous,p,rules))
                    marks[i]=(long)p.ms()-previous.ms()>=rules.pingSpikeDeltaMs()?SPIKE:CONNECTED;
                else if(ParticipantLatency.sameCoverage(previous,p)&&p.stamp().timeUs()>previous.stamp().timeUs())marks[i]=SPARSE;
            }
        }
        return new Plot(series,ParticipantLatency.metrics(points,duration(),rules),xs,ys,marks,color);
    }

    @Override public void render(GuiGraphics g,int mx,int my,float delta) {
        try(var scope=dev.expertpvp.visual.ThemeManager.scope(config,"review",null)){
            g.fillGradient(0,0,width,height,0xff151e32,0xff090f1c);
            String heading=(imported?UiText.tr("expertpvp.ui.imported_untrusted_label_8009a38d")+" · ":"")+title.getString();
            g.drawString(font,font.plainSubstrByWidth(heading,width-26),13,10,0xffeef7ff,false);
            GlassRenderer.panel(g,10,49,width-20,bottom-45,config.theme,1,config.accent,config.secondaryAccent,false);
            g.fill(left-1,top-5,right+1,bottom+1,0xda101a2b);
            axes(g);
            Plot own=includeSelf?ownPlot:null,other=includePeer?peerPlot:null;
            drawPlot(g,own);drawPlot(g,other);
            if(own==null&&other==null)g.drawCenteredString(font,I18n.get(includeSelf||includePeer?"expertpvp.latency.no_samples":"expertpvp.latency.hidden"),width/2,top+(bottom-top)/2,0xffdae5f5);
            int metricsY=bottom+16;
            stats(g,own,14,metricsY);
            stats(g,other,width/2+4,metricsY);
            g.drawString(font,font.plainSubstrByWidth(I18n.get(replay==null?"expertpvp.latency.gaps_only":"expertpvp.latency.gaps"),width-28),14,height-36,MUTED,false);
            super.render(g,mx,my,delta);
            if(range.active)g.drawString(font,range.isOpen()?"▴":"▾",range.getX()+range.getWidth()-14,range.getY()+9,MUTED,false);
            if(!range.isOpen())hover(g,mx,my);
            range.renderPopup(g,mx,my);
        }
    }

    private void axes(GuiGraphics g){
        for(long tick=0;tick<=ceiling;tick+=pingStep){
            int y=bottom-Math.round((bottom-top)*tick/(float)ceiling);
            g.fill(left,y,right,y+1,tick==0?0xff516480:0x50536985);
            String label=tick>=10000?num(tick/1000d)+"k":Long.toString(tick);
            g.drawString(font,label,left-6-font.width(label),y-3,MUTED,false);
        }
        String ms=ReviewText.unit("ms");
        g.drawString(font,ms,left-6-font.width(ms),top-12,MUTED,false);
        int divisions=Math.clamp((right-left)/76,2,8);
        long duration=duration();
        long timeStep=step(Math.max(100_000d,(double)duration/divisions));
        for(long time=0;time<=duration;time+=timeStep){
            int x=left+Math.round((right-left)*(time/(float)duration));
            g.fill(x,top,x+1,bottom+1,0x40536985);
            String label=axisTime(time);
            int labelX=Math.clamp(x-font.width(label)/2,left,right-font.width(label));
            g.drawString(font,label,labelX,bottom+3,MUTED,false);
        }
    }

    private String axisTime(long time){
        long seconds=Math.round(time/1e6);
        if(duration()>=60_000_000L)return String.format(Locale.ROOT,"%d:%02d",seconds/60,seconds%60);
        return num(time/1e6)+" "+ReviewText.unit("s");
    }

    private void drawPlot(GuiGraphics g,Plot p) {
        if(p==null)return;
        for(int i=0;i<p.x().length;i++) {
            int x=p.x()[i], y=p.y()[i], mark=p.marks()[i];
            if(mark>0)line(g,p.x()[i-1],p.y()[i-1],x,y,mark==SPARSE?ThemeManager.alpha(p.color(),.68f):p.color(),mark==SPARSE);
            int size=mark==SPIKE?2:1;
            g.fill(x-size,y-size,x+size+1,y+size+1,mark==SPIKE?0xffffd276:p.color());
        }
    }

    private static void line(GuiGraphics g,int ax,int ay,int bx,int by,int color,boolean dashed) {
        if(ax==bx&&ay==by)return;
        g.pose().pushMatrix();
        g.pose().translate(ax,ay);
        g.pose().rotate((float)Math.atan2(by-ay,bx-ax));
        int length=(int)Math.ceil(Math.hypot(bx-ax,by-ay));
        if(dashed){
            int period=Math.max(9,(length+37)/38);
            for(int start=0;start<length;start+=period)g.fill(start,0,Math.min(start+period*2/3,length),2,color);
        } else g.fill(0,0,length,2,color);
        g.pose().popMatrix();
    }

    private void stats(GuiGraphics g,Plot p,int x,int y) {
        if(p==null)return;
        var m=p.metrics();
        int cardWidth=width/2-14;
        GlassRenderer.rounded(g,x-4,y-4,cardWidth,63,5,0xe719263b);
        g.fill(x-1,y-2,x+19,y-1,p.color());
        String[] rows={
            name(p.series()),
            I18n.get("expertpvp.latency.central",num(m.mean()),num(m.median()),m.p95()),
            I18n.get("expertpvp.latency.range",m.minimum(),m.maximum(),num(m.jitter())),
            I18n.get("expertpvp.latency.spikes",num(m.spikes()),m.largestSpike()==null?"—":"+"+num(m.largestSpike())),
            I18n.get("expertpvp.latency.high",m.highUs()==null?"—":num(m.highUs()/1e6),m.highFraction()==null?"—":Math.round(m.highFraction()*100)+"%"),
            I18n.get("expertpvp.latency.samples",m.samples(),Math.round(m.coverage()*100))
        };
        for(int i=0;i<rows.length;i++)
            g.drawString(font,font.plainSubstrByWidth(rows[i],width/2-20),x,y+i*10,i==0?p.color():0xffe0e8f7,false);
    }

    private static String num(Number number) {return number==null?"—":ReviewText.number(number.doubleValue());}
    private record Hit(Plot plot,int index,long distance) { }
    private Hit nearestSpike(Plot p,int x,int y) {
        if(p==null||x<left-6||x>right+6||y<top-6||y>bottom+6)return null;
        int low=0,high=p.x().length;
        while(low<high){int middle=(low+high)>>>1;if(p.x()[middle]<x-6)low=middle+1;else high=middle;}
        Hit best=null;
        for(int i=low;i<p.x().length&&p.x()[i]<=x+6;i++){
            if(p.marks()[i]!=SPIKE)continue;
            int dx=x-p.x()[i],dy=y-p.y()[i];
            int distance=dx*dx+dy*dy;
            if(distance<=100&&(best==null||distance<best.distance()))best=new Hit(p,i,distance);
        }
        return best;
    }
    private Hit spikeAt(int x,int y) {
        Hit a=nearestSpike(includeSelf?ownPlot:null,x,y),b=nearestSpike(includePeer?peerPlot:null,x,y);
        return a==null?b:b==null||a.distance()<=b.distance()?a:b;
    }
    private void hover(GuiGraphics g,int x,int y) {
        if(x<left||x>right||y<top||y>bottom)return;
        g.fill(x,top,x+1,bottom,0x69cddef4);
        if(x!=hoverX){
            hoverX=x;
            hoverLabels=hoverText(x).stream().map(Component::getVisualOrderText).toList();
        }
        if(!hoverLabels.isEmpty())g.setTooltipForNextFrame(font,hoverLabels,x,y);
    }

    private List<Component> hoverText(int x){
        if((!includeSelf||ownPlot==null)&&(!includePeer||peerPlot==null))return List.of();
        long time=startUs()+Math.round(duration()*((x-left)/(double)(right-left)));
        Point own=includeSelf?closest(ownPlot,time,null):null;
        Point other=includePeer?closest(peerPlot,time,null):null;
        Point anchor=other==null||own!=null&&offset(own,time)<=offset(other,time)?own:other;
        if(anchor==null)return List.of();
        var labels=new ArrayList<Component>(3);
        labels.add(Component.translatable("expertpvp.latency.hover",ReviewText.time(time,startUs())));
        labels.add(hoverRow(I18n.get("expertpvp.latency.you"),anchor==own?own:closest(ownPlot,time,anchor),OWN));
        String opponent=peers.isEmpty()?I18n.get("expertpvp.latency.opponent"):name(peers.get(peer));
        labels.add(hoverRow(opponent,anchor==other?other:closest(peerPlot,time,anchor),OTHER));
        return labels;
    }

    private static Point closest(Plot plot,long time,Point anchor){
        return ParticipantLatency.nearestSample(plot==null?null:plot.series(),time,anchor);
    }

    private static long offset(Point point,long time){return Math.abs(point.stamp().timeUs()-time);}

    private Component hoverRow(String name,Point point,int color){
        String label=point==null?name+" · —":name+" · "+I18n.get("expertpvp.awareness.milliseconds",point.ms())
            +" · "+ReviewText.time(point.stamp().timeUs(),startUs());
        return Component.literal(label).withColor(color&0xffffff);
    }
    @Override public boolean mouseClicked(MouseButtonEvent event,boolean twice) {
        if(range.isOpen()&&range.mouseClicked(event,twice))return true;
        Hit hit=event.button()==0&&replay!=null?spikeAt((int)event.x(),(int)event.y()):null;
        if(hit==null)return super.mouseClicked(event,twice);
        var point=hit.plot().series().points().get(hit.index());
        replay.accept(new KeyMoment(UUID.randomUUID(),point.stamp(),point.round(),MomentKind.PING_RISE,point.quality(),
            Set.of(point.source()),null,point.stamp().eventSeq(),Map.of("ping",(double)point.ms()),""));
        return true;
    }
    @Override public boolean mouseScrolled(double x,double y,double horizontal,double vertical){
        return range.isOpen()&&range.mouseScrolled(x,y,horizontal,vertical)||super.mouseScrolled(x,y,horizontal,vertical);
    }
    @Override public boolean shouldCloseOnEsc(){return range==null||!range.isOpen();}
    @Override public void tick() {if(parent instanceof CombatReviewScreen review){review.tick();if(review.closed())minecraft.setScreen(null);}}
    @Override public void onClose(){minecraft.setScreen(parent);}
    @Override public boolean isPauseScreen(){return false;}
}
