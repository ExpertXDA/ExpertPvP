package dev.expertpvp.screens;

import dev.expertpvp.i18n.UiText;
import dev.expertpvp.core.ExpertPvPClient;
import dev.expertpvp.appearance.*;
import static dev.expertpvp.appearance.AppearanceState.Token.*;
import dev.expertpvp.visual.*;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import java.util.Objects;

/** Non-pausing progress/cancel screen. Worker results are applied by the client owner. */
public final class ReplayOperationScreen extends Screen {
    private final ExpertPvPClient app;private final Runnable cancel;private final String message;
    private UiViewport canvas;
    public ReplayOperationScreen(ExpertPvPClient app,String title,String message,Runnable cancel){super(Component.literal(title));this.app=Objects.requireNonNull(app);this.message=Objects.requireNonNull(message);this.cancel=Objects.requireNonNull(cancel);}
    @Override protected void init(){clearWidgets();canvas=ReplayScreenLayout.fit(ReplayScreenLayout.Kind.OPERATION,width,height);addRenderableWidget(new GlassButton(canvas.canvasWidth()/2-60,canvas.canvasHeight()/2+26,120,24,Component.literal(UiText.tr("expertpvp.ui.cancel_8fbe9b75")),this::onClose,()->app.config().get()));}
    @Override public void render(GuiGraphics gui,int x,int y,float delta){
        try(var scope=ThemeManager.scope(app.config().get(),"library",null)){
            gui.fill(0,0,width,height,ThemeManager.color(BACKGROUND,0xF0080E19));gui.pose().pushMatrix();try{gui.pose().translate((float)canvas.offsetX(),(float)canvas.offsetY());gui.pose().scale((float)canvas.scale(),(float)canvas.scale());int width=canvas.canvasWidth(),height=canvas.canvasHeight();int panelWidth=Math.min(400,width-24);
            GlassRenderer.panel(gui,(width-panelWidth)/2,height/2-56,panelWidth,124,app.config().get().theme,1,app.config().get().accent,app.config().get().secondaryAccent,app.config().get().shadows);
            gui.drawCenteredString(font,title,width/2,height/2-38,ThemeManager.textColor(0xFFF0F1FA));
            gui.drawCenteredString(font,font.plainSubstrByWidth(message,panelWidth-24),width/2,height/2-12,ThemeManager.color(TEXT_SECONDARY,0xFFB8C9DA));super.render(gui,(int)canvas.logicalX(x),(int)canvas.logicalY(y),delta);}finally{gui.pose().popMatrix();}
        }
    }
    private MouseButtonEvent logical(MouseButtonEvent event){return new MouseButtonEvent(canvas.logicalX(event.x()),canvas.logicalY(event.y()),event.buttonInfo());}
    @Override public boolean mouseClicked(MouseButtonEvent event,boolean twice){return super.mouseClicked(logical(event),twice);}
    @Override public boolean mouseReleased(MouseButtonEvent event){return super.mouseReleased(logical(event));}
    @Override public boolean mouseDragged(MouseButtonEvent event,double dx,double dy){return super.mouseDragged(logical(event),dx/canvas.scale(),dy/canvas.scale());}
    @Override public void mouseMoved(double x,double y){super.mouseMoved(canvas.logicalX(x),canvas.logicalY(y));}
    @Override public boolean mouseScrolled(double x,double y,double horizontal,double vertical){return super.mouseScrolled(canvas.logicalX(x),canvas.logicalY(y),horizontal,vertical);}
    @Override public void onClose(){cancel.run();}
    @Override public boolean isPauseScreen(){return false;}
}
