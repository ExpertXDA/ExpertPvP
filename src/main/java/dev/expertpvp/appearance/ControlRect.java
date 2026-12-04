package dev.expertpvp.appearance;

public record ControlRect(int x,int y,int width,int height){public int centerX(){return x+width/2;}public int centerY(){return y+height/2;}public boolean contains(double px,double py){return px>=x&&py>=y&&px<x+width&&py<y+height;}}
