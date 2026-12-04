package dev.expertpvp.appearance;

/** Local screen canvas; physical GUI scale and Minecraft globals are untouched. */
public record UiViewport(int canvasWidth,int canvasHeight,double scale,double offsetX,double offsetY){
    public static UiViewport fit(int width,int height){if(width<1||height<1)throw new IllegalArgumentException("Empty GUI viewport");int cw=Math.max(426,width),ch=Math.max(260,height);double scale=Math.min(width/(double)cw,height/(double)ch);return new UiViewport(cw,ch,scale,(width-cw*scale)/2,(height-ch*scale)/2);}
    public double logicalX(double x){return (x-offsetX)/scale;}public double logicalY(double y){return (y-offsetY)/scale;}
    public ControlRect actual(ControlRect rect){int x=(int)Math.round(offsetX+rect.x()*scale),y=(int)Math.round(offsetY+rect.y()*scale),right=(int)Math.round(offsetX+(rect.x()+rect.width())*scale),bottom=(int)Math.round(offsetY+(rect.y()+rect.height())*scale);return new ControlRect(x,y,Math.max(1,right-x),Math.max(1,bottom-y));}
}
