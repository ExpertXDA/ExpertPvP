package dev.expertpvp.appearance;

/** Local storage-screen canvases. Physical GUI scale and client settings are never changed. */
public final class ReplayScreenLayout {
    public enum Kind {
        RECORD(426,300),TRANSFER(426,326),SETTINGS(426,350),OPERATION(426,260);
        final int width,height;Kind(int width,int height){this.width=width;this.height=height;}
    }
    private ReplayScreenLayout(){}
    public static UiViewport fit(Kind kind,int width,int height){
        if(kind==null||width<1||height<1)throw new IllegalArgumentException("Empty screen viewport");
        int cw=Math.max(kind.width,width),ch=Math.max(kind.height,height);double scale=Math.min(width/(double)cw,height/(double)ch);
        return new UiViewport(cw,ch,scale,(width-cw*scale)/2,(height-ch*scale)/2);
    }
}
