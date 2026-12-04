package dev.expertpvp.appearance;

import java.util.Locale;

/** One straight-alpha sRGB colour; HEX uses CSS RGBA order, rendering uses ARGB. */
public record ThemeColor(int red,int green,int blue,int alpha) {
    public record Hsv(double hue,double saturation,double value) { }
    public ThemeColor { channel(red);channel(green);channel(blue);channel(alpha); }
    private static void channel(int value){if(value<0||value>255)throw new IllegalArgumentException("Цвет: допустимы значения 0–255");}
    public int argb(){return alpha<<24|red<<16|green<<8|blue;}
    public static ThemeColor argb(int value){return new ThemeColor(value>>>16&255,value>>>8&255,value&255,value>>>24);}
    public String hex(){return String.format(Locale.ROOT,"#%02X%02X%02X%02X",red,green,blue,alpha);}
    public String rgbHex(){return String.format(Locale.ROOT,"#%02X%02X%02X",red,green,blue);}
    public static ThemeColor parseHex(String value){
        if(value==null||!(value.length()==7||value.length()==9)||value.charAt(0)!='#')throw new IllegalArgumentException("HEX: #RRGGBB или #RRGGBBAA");
        long rgba=0;for(int i=1;i<value.length();i++){char c=value.charAt(i);int n=c>='0'&&c<='9'?c-'0':c>='A'&&c<='F'?c-'A'+10:c>='a'&&c<='f'?c-'a'+10:-1;if(n<0)throw new IllegalArgumentException("HEX содержит неверный символ");rgba=rgba*16+n;}
        if(value.length()==7)rgba=rgba*256+255;
        return new ThemeColor((int)(rgba>>>24)&255,(int)(rgba>>>16)&255,(int)(rgba>>>8)&255,(int)rgba&255);
    }
    public static ThemeColor hsv(double hue,double saturation,double value,int alpha){
        if(!Double.isFinite(hue)||hue<0||hue>360||!Double.isFinite(saturation)||saturation<0||saturation>1||!Double.isFinite(value)||value<0||value>1)throw new IllegalArgumentException("HSV: H 0–360°, S/V 0–100%");
        double h=(hue==360?0:hue)/60,c=value*saturation,x=c*(1-Math.abs(h%2-1)),m=value-c;double r=0,g=0,b=0;
        switch((int)h){case 0->{r=c;g=x;}case 1->{r=x;g=c;}case 2->{g=c;b=x;}case 3->{g=x;b=c;}case 4->{r=x;b=c;}default->{r=c;b=x;}}
        return new ThemeColor((int)Math.round((r+m)*255),(int)Math.round((g+m)*255),(int)Math.round((b+m)*255),alpha);
    }
    public Hsv toHsv(){double r=red/255d,g=green/255d,b=blue/255d,max=Math.max(r,Math.max(g,b)),min=Math.min(r,Math.min(g,b)),d=max-min,h=0;if(d!=0){if(max==r)h=60*((g-b)/d%6);else if(max==g)h=60*((b-r)/d+2);else h=60*((r-g)/d+4);if(h<0)h+=360;}return new Hsv(h,max==0?0:d/max,max);}
    public ThemeColor over(ThemeColor background){double a=alpha/255d,ba=background.alpha/255d,out=a+ba*(1-a);if(out==0)return new ThemeColor(0,0,0,0);return new ThemeColor((int)Math.round((red*a+background.red*ba*(1-a))/out),(int)Math.round((green*a+background.green*ba*(1-a))/out),(int)Math.round((blue*a+background.blue*ba*(1-a))/out),(int)Math.round(out*255));}
    private static double linear(int value){double x=value/255d;return x<=.04045?x/12.92:Math.pow((x+.055)/1.055,2.4);}
    public double luminance(){return .2126*linear(red)+.7152*linear(green)+.0722*linear(blue);}
    public static double contrast(ThemeColor foreground,ThemeColor background,ThemeColor backdrop){var bg=background.over(backdrop);var fg=foreground.over(bg);double a=fg.luminance(),b=bg.luminance();return (Math.max(a,b)+.05)/(Math.min(a,b)+.05);}
}
