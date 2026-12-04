package dev.expertpvp.appearance;

import dev.expertpvp.config.*;
import java.util.*;
import static dev.expertpvp.appearance.AppearanceState.*;

public final class ThemeEngine {
    private ThemeEngine(){}
    public static ThemeTokens builtin(ClientConfig.Theme theme,int accent,int secondary){
        var c=new EnumMap<Token,Integer>(Token.class);int[] values={0xFF080C14,0xE0121827,0xFFF0F1FA,0xFFAAADC5,0x708CA1BD,0xFF000000|accent,0xFF000000|secondary,0xFFFF6B85,0xFF84BCFF,0xFFD4A2FF,0xFF7CE0AF,0xFFFFCD75,0xFFFF7890,0x60000000,0x5071D9FF};for(int i=0;i<values.length;i++)c.put(Token.values()[i],values[i]);
        int radius=6,duration=160;if(theme==ClientConfig.Theme.MINIMAL){c.put(Token.SURFACE,0xE0090D16);c.put(Token.BORDER,0x40556272);radius=3;duration=0;}else if(theme==ClientConfig.Theme.CLASSIC){c.put(Token.SURFACE,0xE010131B);c.put(Token.BORDER,0xFF747F95);radius=0;duration=100;}
        return new ThemeTokens(theme,c,List.of(new GradientStop(0,c.get(Token.ACCENT1)),new GradientStop(1,c.get(Token.ACCENT2))),radius,duration,Easing.EASE_OUT,false,true);
    }
    private static ThemeTokens apply(ThemeTokens parent,Patch patch,ClientConfig legacy){
        if(patch==null)return parent;var base=patch.theme()==null?parent:builtin(patch.theme(),legacy.accent,legacy.secondaryAccent);var colors=new EnumMap<Token,Integer>(Token.class);colors.putAll(base.colors());colors.putAll(patch.colors());return new ThemeTokens(base.theme(),colors,patch.gradient().isEmpty()?base.gradient():patch.gradient(),patch.cornerRadius()==null?base.cornerRadius():patch.cornerRadius(),patch.durationMs()==null?base.durationMs():patch.durationMs(),patch.easing()==null?base.easing():patch.easing(),parent.reducedMotion(),parent.decorations());
    }
    private static boolean gradientExplicit(boolean inherited,Patch patch){if(patch==null)return inherited;return !patch.gradient().isEmpty()||patch.theme()==null&&inherited;}
    public static ThemeTokens resolve(AppearanceState state,ClientConfig legacy,String serverId,String windowId,String widgetId){
        var result=apply(builtin(legacy.theme,legacy.accent,legacy.secondaryAccent),state.global(),legacy);boolean explicitGradient=gradientExplicit(false,state.global());
        var server=serverId==null?null:state.servers().get(serverId);if(server!=null){result=apply(result,server.global(),legacy);explicitGradient=gradientExplicit(explicitGradient,server.global());}
        if(windowId!=null){var patch=state.windows().get(windowId);result=apply(result,patch,legacy);explicitGradient=gradientExplicit(explicitGradient,patch);if(server!=null){patch=server.windows().get(windowId);result=apply(result,patch,legacy);explicitGradient=gradientExplicit(explicitGradient,patch);}}
        if(widgetId!=null){var old=legacy.widgets.get(widgetId.startsWith("hud.")?widgetId.substring(4):widgetId);if(old!=null&&old.theme!=null){result=apply(result,new Patch(old.theme,Map.of(),List.of(),null,null,null),legacy);explicitGradient=false;}var patch=state.widgets().get(widgetId);result=apply(result,patch,legacy);explicitGradient=gradientExplicit(explicitGradient,patch);if(server!=null){patch=server.widgets().get(widgetId);result=apply(result,patch,legacy);explicitGradient=gradientExplicit(explicitGradient,patch);}}
        boolean reduced=legacy.reducedMotion||state.reducedMotion(),decorative=state.decorations()&&legacy.animations;
        var gradient=explicitGradient?result.gradient():List.of(new GradientStop(0,result.color(Token.ACCENT1)),new GradientStop(1,result.color(Token.ACCENT2)));
        return new ThemeTokens(result.theme(),result.colors(),gradient,result.cornerRadius(),reduced||!decorative?0:result.durationMs(),result.easing(),reduced,decorative);
    }
    public static ClientConfig legacyDraft(AppearanceState state,ClientConfig legacy,String serverId,String windowId,String widgetId){var tokens=resolve(state,legacy,serverId,windowId,widgetId);var draft=ConfigManager.copy(legacy);draft.theme=tokens.theme();draft.accent=tokens.color(Token.ACCENT1)&0xFFFFFF;draft.secondaryAccent=tokens.color(Token.ACCENT2)&0xFFFFFF;draft.reducedMotion=tokens.reducedMotion();draft.animations=tokens.decorations();if(!state.decorations()){draft.shadows=false;draft.keyGlow=false;draft.liquidGlass=false;}return draft;}
    public static Patch asPatch(ThemeTokens tokens){return new Patch(tokens.theme(),tokens.colors(),tokens.gradient(),tokens.cornerRadius(),tokens.durationMs(),tokens.easing());}
    public static ThemeColor sampleGradient(List<GradientStop> stops,double position){validateGradient(stops);if(stops.isEmpty()||!Double.isFinite(position)||position<0||position>1)throw new IllegalArgumentException("Положение градиента: 0–100%");for(int i=1;i<stops.size();i++)if(position<=stops.get(i).position()){var a=stops.get(i-1);var b=stops.get(i);double t=(position-a.position())/(b.position()-a.position());var ca=ThemeColor.argb(a.argb());var cb=ThemeColor.argb(b.argb());return new ThemeColor((int)Math.round(ca.red()+(cb.red()-ca.red())*t),(int)Math.round(ca.green()+(cb.green()-ca.green())*t),(int)Math.round(ca.blue()+(cb.blue()-ca.blue())*t),(int)Math.round(ca.alpha()+(cb.alpha()-ca.alpha())*t));}return ThemeColor.argb(stops.getLast().argb());}
}
