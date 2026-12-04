package dev.expertpvp.appearance;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ReplayScreenLayoutTest {
    @Test void allStorageCanvasesFitGuiScalesWithoutMovingGlobalCoordinates(){
        for(var kind:ReplayScreenLayout.Kind.values())for(int[] gui:new int[][]{{640,360},{426,240},{320,180},{427,241},{1920,1080}}){var canvas=ReplayScreenLayout.fit(kind,gui[0],gui[1]);assertTrue(canvas.scale()>0&&canvas.scale()<=1);assertTrue(canvas.offsetX()>=0&&canvas.offsetY()>=0);assertTrue(canvas.offsetX()+canvas.canvasWidth()*canvas.scale()<=gui[0]+1e-9);assertTrue(canvas.offsetY()+canvas.canvasHeight()*canvas.scale()<=gui[1]+1e-9);double logicalX=173.25,logicalY=129.75;assertEquals(logicalX,canvas.logicalX(canvas.offsetX()+logicalX*canvas.scale()),1e-9);assertEquals(logicalY,canvas.logicalY(canvas.offsetY()+logicalY*canvas.scale()),1e-9);}
    }
    @Test void minimumCanvasesKeepActualLastRowsAndFooterActionsSeparate(){
        for(int[] gui:new int[][]{{640,360},{426,240},{320,180}}){
            var settings=ReplayScreenLayout.fit(ReplayScreenLayout.Kind.SETTINGS,gui[0],gui[1]);assertSeparate(settings,new ControlRect(16,254,settings.canvasWidth()-32,24),new ControlRect(16,settings.canvasHeight()-34,180,24));
            var transfer=ReplayScreenLayout.fit(ReplayScreenLayout.Kind.TRANSFER,gui[0],gui[1]);int h=transfer.canvasHeight(),y=Math.max(38,h/2-96);assertSeparate(transfer,new ControlRect(12,y+66,200,24),new ControlRect(12,h-68,200,24));assertTrue(y+98+54<h-82,"Private export explanation has room above status/footer");
            var record=ReplayScreenLayout.fit(ReplayScreenLayout.Kind.RECORD,gui[0],gui[1]);h=record.canvasHeight();int rows=Math.max(1,(h-204)/28);assertSeparate(record,new ControlRect(12,72+(rows-1)*28,200,24),new ControlRect(12,h-104,180,24));
            var operation=ReplayScreenLayout.fit(ReplayScreenLayout.Kind.OPERATION,gui[0],gui[1]);var actual=operation.actual(new ControlRect(operation.canvasWidth()/2-60,operation.canvasHeight()/2+26,120,24));assertTrue(actual.x()>=0&&actual.y()>=0&&actual.x()+actual.width()<=gui[0]&&actual.y()+actual.height()<=gui[1]);
        }
    }
    private static void assertSeparate(UiViewport canvas,ControlRect above,ControlRect below){assertTrue(above.y()+above.height()<=below.y());var a=canvas.actual(above);var b=canvas.actual(below);assertTrue(a.y()+a.height()<=b.y());assertTrue(b.y()+b.height()<=Math.round(canvas.offsetY()+canvas.canvasHeight()*canvas.scale()));}
}
