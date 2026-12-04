package dev.expertpvp.visual;

import net.minecraft.client.gui.navigation.ScreenRectangle;
import org.joml.Matrix3x2f;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Literal GUI bounds/submission invariants. Source-aware test; no Minecraft instance or GPU proof. */
final class GuiScissorTest {
    @Test void absentClipPreservesWholeGeometryIncludingNegativeCoordinates(){
        var geometry=new ScreenRectangle(-12,-7,40,31);
        assertEquals(new ScreenRectangle(-12,-7,40,31),GuiScissor.bounds(geometry,null));
        assertEquals(ScreenRectangle.empty(),GuiScissor.bounds(ScreenRectangle.empty(),null));
    }

    @Test void intersectionClipsAllFourSidesAndSupportsNegativeGuiCoordinates(){
        var geometry=new ScreenRectangle(-5,-7,20,30);
        assertEquals(new ScreenRectangle(-2,-3,10,9),GuiScissor.bounds(geometry,new ScreenRectangle(-2,-3,10,9)));
        assertEquals(new ScreenRectangle(5,4,10,8),GuiScissor.bounds(geometry,new ScreenRectangle(5,4,20,8)));
        assertEquals(new ScreenRectangle(-5,-7,20,30),GuiScissor.bounds(geometry,new ScreenRectangle(-100,-100,200,200)));
        assertEquals(new ScreenRectangle(-5,-7,20,30),GuiScissor.bounds(geometry,geometry));
    }

    @Test void touchingEdgesDisjointAndEmptyClipsProduceNoRenderableBounds(){
        var geometry=new ScreenRectangle(-5,-7,20,30);
        for(var clip:new ScreenRectangle[]{new ScreenRectangle(15,-7,5,5),new ScreenRectangle(-5,23,5,5),
            new ScreenRectangle(-20,-7,15,5),new ScreenRectangle(-5,-20,5,13),
            new ScreenRectangle(200,200,10,10),new ScreenRectangle(0,0,0,10),new ScreenRectangle(0,0,10,0)})
            assertNull(GuiScissor.bounds(geometry,clip),"Clip has no positive-area overlap: "+clip);
        assertNull(GuiScissor.bounds(new ScreenRectangle(0,0,0,20),new ScreenRectangle(-5,-5,10,40)));
        assertNull(GuiScissor.bounds(new ScreenRectangle(0,0,20,0),new ScreenRectangle(-5,-5,40,10)));
    }

    @Test void transformedGeometryIsIntersectedInActualGuiSpace(){
        var pose=new Matrix3x2f().translate(100,40).scale(1.5f,2);
        var geometry=new ScreenRectangle(0,0,20,30).transformMaxBounds(pose);
        assertEquals(new ScreenRectangle(100,40,30,60),geometry);
        assertEquals(new ScreenRectangle(110,55,15,20),GuiScissor.bounds(geometry,new ScreenRectangle(110,55,15,20)));
        // Exact quarter-turn coefficients avoid trigonometric rounding at integer borders.
        var rotated=new ScreenRectangle(0,0,20,30).transformMaxBounds(new Matrix3x2f().set(0,1,-1,0,100,40));
        assertEquals(new ScreenRectangle(70,40,30,20),rotated);
        assertEquals(new ScreenRectangle(75,45,25,15),GuiScissor.bounds(rotated,new ScreenRectangle(75,45,50,50)));
    }

    @Test void glassSubmissionKeepsCapturedClipAndCopiedPoseWhenCallerMovesOn(){
        var guiPose=new Matrix3x2f().translate(100,40).scale(1.5f,2);
        var mesh=new GlassRenderer.Mesh(new GlassRenderer.Quad[0],20,30,4);
        var geometry=new ScreenRectangle(-4,-4,28,38).transformMaxBounds(guiPose);
        var currentClip=new ScreenRectangle(110,55,15,20);
        // Matches submission ownership: copy the current GUI pose, capture its immutable ScreenRectangle.
        var submitted=new GlassMeshState(mesh,new Matrix3x2f(guiPose),1,0,geometry,currentClip);
        guiPose.identity().translate(-1000,-1000);currentClip=new ScreenRectangle(0,0,1,1);
        assertEquals(new ScreenRectangle(110,55,15,20),submitted.scissorArea());
        assertEquals(new ScreenRectangle(110,55,15,20),submitted.bounds());
        assertEquals(new Matrix3x2f().translate(100,40).scale(1.5f,2),submitted.pose());
        assertNotEquals(currentClip,submitted.scissorArea());
        var hidden=new GlassMeshState(mesh,new Matrix3x2f(),1,0,new ScreenRectangle(0,0,10,10),new ScreenRectangle(20,20,10,10));
        assertNull(hidden.bounds());assertEquals(new ScreenRectangle(20,20,10,10),hidden.scissorArea());
    }

    @Test void oldGlassConstructorPreservesUnclippedCallers(){
        var geometry=new ScreenRectangle(-4,-4,28,38);
        var submitted=new GlassMeshState(new GlassRenderer.Mesh(new GlassRenderer.Quad[0],20,30,4),new Matrix3x2f(),.7f,0,geometry);
        assertNull(submitted.scissorArea());assertEquals(geometry,submitted.bounds());
    }

    @Test void liquidStateUsesTheSameClipWithoutInitializingItsGpuPipeline(){
        var geometry=new ScreenRectangle(-5,-4,30,42);var clip=new ScreenRectangle(0,10,20,12);
        var submitted=new LiquidGlassState(new Matrix3x2f(),20,30,0xFFFFFFFF,7,10,null,geometry,clip);
        assertEquals(new ScreenRectangle(0,10,20,12),submitted.bounds());assertEquals(clip,submitted.scissorArea());
        var legacy=new LiquidGlassState(new Matrix3x2f(),20,30,0xFFFFFFFF,7,10,null,geometry);
        assertNull(legacy.scissorArea());assertEquals(geometry,legacy.bounds());
        // pipeline(), buildVertices() and texture binding are deliberately not invoked in this pure test.
    }
}
