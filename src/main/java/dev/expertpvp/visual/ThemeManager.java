package dev.expertpvp.visual;

import dev.expertpvp.config.ClientConfig;
import dev.expertpvp.appearance.*;
import java.util.*;
import java.util.function.Supplier;
import static dev.expertpvp.appearance.AppearanceState.*;

public final class ThemeManager {
    public static final int TEXT = 0xFFF0F1FA, MUTED = 0xFFAAADC5;
    private record Binding(Supplier<AppearanceState> state,Supplier<String> server){}
    private record Key(ClientConfig.Theme theme,int accent,int secondary,boolean animations,boolean reduced,String server,String window,String widget,ClientConfig.Theme widgetTheme){}
    private record Style(AppearanceState state,String server,ThemeTokens tokens,Set<Token> colors,boolean theme,boolean gradient,boolean radius,boolean duration,boolean easing){}
    private record Frame(Style style,Frame previous){}
    private static volatile Binding binding;
    private static final ThreadLocal<Frame> ACTIVE=new ThreadLocal<>();
    private static AppearanceState cachedState;
    private static final Map<Key,Style> CACHE=new LinkedHashMap<>(64,.75f,true){@Override protected boolean removeEldestEntry(Map.Entry<Key,Style> item){return size()>256;}};
    /** These callbacks read immutable preferences/identity only; they never own Minecraft state. */
    public static synchronized void install(Supplier<AppearanceState> preferences,Supplier<String> server){binding=new Binding(Objects.requireNonNull(preferences),Objects.requireNonNull(server));cachedState=null;CACHE.clear();}
    public static synchronized void clearBinding(){binding=null;cachedState=null;CACHE.clear();}
    public static final class Scope implements AutoCloseable {
        private final Frame frame;private boolean closed;
        private Scope(Frame frame){this.frame=frame;}
        @Override public void close(){if(closed||frame==null)return;if(ACTIVE.get()!=frame)throw new IllegalStateException("Appearance scope closed out of order");closed=true;if(frame.previous()==null)ACTIVE.remove();else ACTIVE.set(frame.previous());}
    }
    private static final Scope EMPTY=new Scope(null);
    public static Scope scope(ClientConfig config,String window,String widget){var current=ACTIVE.get();if(current!=null)return scope(current.style().state(),config,current.style().server(),window,widget);var installed=binding;if(installed==null)return EMPTY;return scope(installed.state().get(),config,installed.server().get(),window,widget);}
    public static Scope scope(AppearanceState state,ClientConfig config,String server,String window,String widget){var frame=new Frame(style(state,config,server,window,widget),ACTIVE.get());ACTIVE.set(frame);return new Scope(frame);}
    private static synchronized Style style(AppearanceState state,ClientConfig config,String server,String window,String widget){
        if(cachedState!=state){cachedState=state;CACHE.clear();}String legacyId=widget!=null&&widget.startsWith("hud.")?widget.substring(4):widget;var oldWidget=legacyId==null?null:config.widgets.get(legacyId);var key=new Key(config.theme,config.accent,config.secondaryAccent,config.animations,config.reducedMotion,server,window,widget,oldWidget==null?null:oldWidget.theme);var existing=CACHE.get(key);if(existing!=null)return existing;
        var flags=new Flags();flags.add(state.global());var specific=server==null?null:state.servers().get(server);if(specific!=null)flags.add(specific.global());if(window!=null){flags.add(state.windows().get(window));if(specific!=null)flags.add(specific.windows().get(window));}if(widget!=null){if(oldWidget!=null&&oldWidget.theme!=null)flags.add(new Patch(oldWidget.theme,Map.of(),List.of(),null,null,null));flags.add(state.widgets().get(widget));if(specific!=null)flags.add(specific.widgets().get(widget));}var result=new Style(state,server,ThemeEngine.resolve(state,config,server,window,widget),Set.copyOf(flags.colors),flags.theme,flags.gradient,flags.radius,flags.duration,flags.easing);CACHE.put(key,result);return result;
    }
    private static final class Flags {final EnumSet<Token> colors=EnumSet.noneOf(Token.class);boolean theme,gradient,radius,duration,easing;void add(Patch patch){if(patch==null)return;if(patch.theme()!=null){theme=true;colors.clear();gradient=radius=duration=easing=false;}colors.addAll(patch.colors().keySet());gradient|=!patch.gradient().isEmpty();radius|=patch.cornerRadius()!=null;duration|=patch.durationMs()!=null;easing|=patch.easing()!=null;}}
    private static Style active(){var current=ACTIVE.get();return current==null?null:current.style();}
    public static ThemeTokens currentTokens(){var current=active();return current==null?null:current.tokens();}
    public static boolean overridden(Token token){var current=active();return current!=null&&current.colors().contains(token);}
    public static int color(Token token,int legacyFallback){var current=active();return current!=null&&current.colors().contains(token)?current.tokens().color(token):legacyFallback;}
    public static int textColor(int legacyFallback){if(legacyFallback==DesignTokens.TEXT||legacyFallback==TEXT)return color(Token.TEXT_PRIMARY,legacyFallback);if(legacyFallback==DesignTokens.SECONDARY||legacyFallback==DesignTokens.QUIET||legacyFallback==MUTED)return color(Token.TEXT_SECONDARY,legacyFallback);return legacyFallback;}
    public static ClientConfig.Theme panelTheme(ClientConfig.Theme legacy){var current=active();return current!=null&&current.theme()?current.tokens().theme():legacy;}
    public static int radius(int legacy){var current=active();return current!=null&&current.radius()?current.tokens().cornerRadius():legacy;}
    public static boolean motionAllowed(){var current=active();return current==null||!current.tokens().reducedMotion()&&current.tokens().decorations();}
    public static boolean decorationsAllowed(){var current=active();return current==null||current.tokens().decorations();}
    public static boolean animate(ClientConfig config){return config.animations&&!config.reducedMotion&&motionAllowed();}
    public static double duration(double legacySeconds){var current=active();return current!=null&&current.duration()?current.tokens().durationMs()/1000d:legacySeconds;}
    public static float easing(float progress){var current=active();if(current==null||!current.easing())return AnimationEngine.easeOut(progress);float t=Math.clamp(progress,0,1);return switch(current.tokens().easing()){case LINEAR->t;case EASE_OUT->AnimationEngine.easeOut(t);case SMOOTH->t*t*(3-2*t);};}
    public static boolean customPanel(){var current=active();return current!=null&&(current.gradient()||current.radius()||current.colors().contains(Token.SURFACE)||current.colors().contains(Token.BORDER)||current.colors().contains(Token.SHADOW)||current.colors().contains(Token.GLOW)||current.colors().contains(Token.ACCENT1)&&(current.tokens().color(Token.ACCENT1)>>>24)!=255||current.colors().contains(Token.ACCENT2)&&(current.tokens().color(Token.ACCENT2)>>>24)!=255);}
    public static boolean gradientOverridden(){var current=active();return current!=null&&current.gradient();}
    private ThemeManager() { }
    public static int alpha(int rgb, float opacity) {
        int a = rgb >>> 24;
        return (Math.clamp(Math.round(a * opacity), 0, 255) << 24) | (rgb & 0xFFFFFF);
    }
    public static int mix(int a, int b, float t) {
        t = Math.clamp(t, 0, 1);
        return (int)(((a >>> 24) * (1-t) + (b >>> 24) * t)) << 24
            | (int)(((a >> 16 & 255) * (1-t) + (b >> 16 & 255) * t)) << 16
            | (int)(((a >> 8 & 255) * (1-t) + (b >> 8 & 255) * t)) << 8
            | (int)(((a & 255) * (1-t) + (b & 255) * t));
    }
    public static ClientConfig.Theme theme(ClientConfig c, ClientConfig.Widget w) { return panelTheme(w.theme == null ? c.theme : w.theme); }
}
