package dev.expertpvp.hud;

import dev.expertpvp.config.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class HudLayoutTest {
    @Test void layoutsStayVisibleAcrossResolutionGuiScaleAndOversizedEffects() {
        ClientConfig config=new ClientConfig();
        for(var anchor:ClientConfig.Anchor.values())for(int width:new int[]{320,640,1920,3840})for(int height:new int[]{180,360,1080,2160}) {
            var w=config.widgets.get("effects");w.anchor=anchor;w.x=.9;w.y=-.9;w.scale=3;
            var b=HudLayout.resolve(w,width,height,750,800,w.scale);
            assertTrue(b.x()>=0&&b.y()>=0);assertTrue(b.x()+b.width()<=width+.01);assertTrue(b.y()+b.height()<=height+.01);
        }
    }
    @Test void normalizedAnchorPlacementRoundTripsAndTracksCenter() {
        var w=new ClientConfig.Widget();w.anchor=ClientConfig.Anchor.CENTER;
        HudLayout.place(w,250,150,640,360,140,60);
        var a=HudLayout.resolve(w,640,360,140,60,1);
        assertEquals(250,a.x(),.001);assertEquals(150,a.y(),.001);
        var b=HudLayout.resolve(w,1280,720,140,60,1);
        assertEquals(640,b.x()+b.width()/2,.001);assertEquals(360,b.y()+b.height()/2,.001);
    }
    @Test void undoRedoBranchAndResetPreservePreviousDraft() {
        var history=new EditHistory();var c=new ClientConfig();
        history.record(c);c.widgets.get("health").scale=2;
        c=history.undo(c);assertEquals(.82f,c.widgets.get("health").scale);
        c=history.redo(c);assertEquals(2,c.widgets.get("health").scale);
        c=history.undo(c);history.record(c);c.widgets.get("health").scale=3;
        assertEquals(3,history.redo(c).widgets.get("health").scale);
    }
}
