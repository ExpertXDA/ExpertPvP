package dev.expertpvp.review;

import dev.expertpvp.appearance.*;
import dev.expertpvp.appearance.AppearanceState.*;
import dev.expertpvp.analytics.CardDefinitions;
import java.util.*;

/** Deterministic grid and preference edits; no combat summary mutation. */
public final class ReviewLayout {
    public record Placement(String id,int x,int y,int width,int height){}
    public record Grid(List<Placement> cards,int contentHeight){public Grid{cards=List.copyOf(cards);}}
    private ReviewLayout(){}
    public static ReviewOptions normalize(ReviewOptions source,Set<String> actualMetricIds){
        if(actualMetricIds.isEmpty())return source;
        if(actualMetricIds.size()>64)throw new IllegalArgumentException("Слишком много карточек");
        var choices=new HashMap<String,Card>();source.cards().forEach(card->choices.put(card.id(),card));
        if(actualMetricIds.stream().allMatch(choices::containsKey))return source;
        var catalog=new LinkedHashSet<String>();for(var group:CardDefinitions.all())catalog.addAll(group.metricIds());catalog.addAll(new TreeSet<>(actualMetricIds));
        if(catalog.size()>64){catalog.clear();catalog.addAll(new TreeSet<>(actualMetricIds));}
        for(var saved:source.ordered())if(!CardDefinitions.ids().contains(saved.id())&&catalog.size()<64)catalog.add(saved.id());
        var groups=new ArrayList<>(CardDefinitions.all());groups.sort(Comparator.comparingInt(group->choices.containsKey(group.id())?choices.get(group.id()).order():CardDefinitions.all().indexOf(group)));
        var ordered=new LinkedHashSet<String>();for(var group:groups)for(var id:group.metricIds())if(catalog.contains(id))ordered.add(id);var remaining=new TreeSet<>(catalog);remaining.removeAll(ordered);ordered.addAll(remaining);
        var cards=new ArrayList<Card>();int at=0;for(String id:ordered){Card saved=choices.get(id);if(saved==null){var group=CardDefinitions.all().stream().filter(g->g.metricIds().contains(id)).findFirst().orElse(null);Card inherited=group==null?null:choices.get(group.id());saved=new Card(id,at,inherited==null||inherited.visible(),inherited==null?1:inherited.widthUnits(),inherited==null?1:inherited.heightUnits());}cards.add(saved);at++;}
        var ranks=new HashMap<String,Integer>();at=0;for(String id:ordered)ranks.put(id,at++);cards.sort(Comparator.comparingInt(Card::order).thenComparingInt(card->ranks.get(card.id())));
        return new ReviewOptions(renumber(cards),source.compact(),source.columns());
    }
    private static List<Card> renumber(List<Card> cards){var result=new ArrayList<Card>();for(int i=0;i<cards.size();i++){var c=cards.get(i);result.add(new Card(c.id(),i,c.visible(),c.widthUnits(),c.heightUnits()));}return List.copyOf(result);}
    public static ReviewOptions visible(ReviewOptions source,String id,boolean visible){return edit(source,id,c->new Card(c.id(),c.order(),visible,c.widthUnits(),c.heightUnits()));}
    public static ReviewOptions resize(ReviewOptions source,String id,int width,int height){return edit(source,id,c->new Card(c.id(),c.order(),c.visible(),width,height));}
    private static ReviewOptions edit(ReviewOptions source,String id,java.util.function.UnaryOperator<Card> edit){var list=new ArrayList<Card>();boolean found=false;for(var c:source.cards()){if(c.id().equals(id)){list.add(edit.apply(c));found=true;}else list.add(c);}if(!found)throw new IllegalArgumentException("Карточка не найдена");return new ReviewOptions(list,source.compact(),source.columns());}
    public static ReviewOptions move(ReviewOptions source,String id,String beforeId){var cards=new ArrayList<>(source.ordered());var selected=cards.stream().filter(c->c.id().equals(id)).findFirst().orElseThrow();if(Objects.equals(id,beforeId))return source;cards.remove(selected);int target=beforeId==null?cards.size():java.util.stream.IntStream.range(0,cards.size()).filter(i->cards.get(i).id().equals(beforeId)).findFirst().orElseThrow();cards.add(target,selected);return new ReviewOptions(renumber(cards),source.compact(),source.columns());}
    public static Grid grid(ReviewOptions options,Set<String> selectedMetrics,int x,int y,int width){int columns=options.columns(),gap=6,unit=Math.max(1,(width-gap*(columns-1))/columns),row=options.compact()?59:82;var occupied=new ArrayList<boolean[]>();var result=new ArrayList<Placement>();int extent=0;for(var card:options.ordered()){if(!card.visible()||!selectedMetrics.contains(card.id()))continue;int span=Math.min(columns,card.widthUnits()),height=card.heightUnits(),cy=0,cx=0;boolean found=false;while(!found){while(occupied.size()<cy+height)occupied.add(new boolean[columns]);for(cx=0;cx<=columns-span;cx++){boolean free=true;for(int yy=cy;yy<cy+height;yy++)for(int xx=cx;xx<cx+span;xx++)free&=!occupied.get(yy)[xx];if(free){found=true;break;}}if(!found)cy++;}for(int yy=cy;yy<cy+height;yy++)for(int xx=cx;xx<cx+span;xx++)occupied.get(yy)[xx]=true;int ch=row*height+gap*(height-1);result.add(new Placement(card.id(),x+cx*(unit+gap),y+cy*(row+gap),unit*span+gap*(span-1),ch));extent=Math.max(extent,(cy+height)*(row+gap)-gap);}return new Grid(result,extent);}
    public static UiViewport viewport(int width,int height){int cw=Math.max(640,width),ch=Math.max(360,height);double scale=Math.min(width/(double)cw,height/(double)ch);return new UiViewport(cw,ch,scale,(width-cw*scale)/2,(height-ch*scale)/2);}
}
