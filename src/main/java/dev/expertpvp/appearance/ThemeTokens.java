package dev.expertpvp.appearance;

import dev.expertpvp.config.ClientConfig;
import java.util.*;

public record ThemeTokens(ClientConfig.Theme theme,Map<AppearanceState.Token,Integer> colors,List<AppearanceState.GradientStop> gradient,
                          int cornerRadius,int durationMs,AppearanceState.Easing easing,boolean reducedMotion,boolean decorations){
    public ThemeTokens{colors=Map.copyOf(colors);gradient=List.copyOf(gradient);}
    public int color(AppearanceState.Token token){return Objects.requireNonNull(colors.get(token));}
    public boolean lowContrast(){return contrast()<4.5;}
    public double contrast(){return ThemeColor.contrast(ThemeColor.argb(color(AppearanceState.Token.TEXT_PRIMARY)),ThemeColor.argb(color(AppearanceState.Token.SURFACE)),ThemeColor.argb(color(AppearanceState.Token.BACKGROUND)).over(ThemeColor.argb(0xFF080C14)));}
}
