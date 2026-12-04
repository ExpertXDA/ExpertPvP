package dev.expertpvp.appearance;

import dev.expertpvp.config.ClientConfig;
import java.util.*;
import static dev.expertpvp.appearance.AppearanceState.*;

/** Local transaction; applying or persisting it is explicitly the caller's decision. */
public final class AppearanceEditor {
    private final AppearanceTarget target;private final AppearanceState initial;private AppearanceState current,gesture;private final Deque<AppearanceState> undo=new ArrayDeque<>(),redo=new ArrayDeque<>();
    public AppearanceEditor(AppearanceState initial,AppearanceTarget target){this.initial=Objects.requireNonNull(initial);current=initial;this.target=Objects.requireNonNull(target);}
    public AppearanceState state(){return current;}public AppearanceState initial(){return initial;}public AppearanceTarget target(){return target;}public boolean canUndo(){return !undo.isEmpty();}public boolean canRedo(){return !redo.isEmpty();}
    public void replace(AppearanceState value){if(current.equals(value))return;if(gesture==null){if(undo.size()==64)undo.removeFirst();undo.addLast(current);redo.clear();}current=value;}
    public void beginGesture(){if(gesture==null)gesture=current;}
    public void endGesture(){if(gesture==null)return;var before=gesture;gesture=null;if(!before.equals(current)){if(undo.size()==64)undo.removeFirst();undo.addLast(before);redo.clear();}}
    public void color(Token token,ThemeColor value){replace(current.withPatch(target,current.patch(target).color(token,value.argb())));}
    public void theme(ClientConfig.Theme theme){var p=current.patch(target);replace(current.withPatch(target,new Patch(theme,p.colors(),p.gradient(),p.cornerRadius(),p.durationMs(),p.easing())));}
    public void gradient(List<GradientStop> stops){var p=current.patch(target);replace(current.withPatch(target,new Patch(p.theme(),p.colors(),stops,p.cornerRadius(),p.durationMs(),p.easing())));}
    public void reset(){replace(current.withPatch(target,Patch.empty()));}
    public void undo(){if(!undo.isEmpty()){redo.addLast(current);current=undo.removeLast();}}
    public void redo(){if(!redo.isEmpty()){undo.addLast(current);current=redo.removeLast();}}
    public void palette(int index,ThemeColor value){if(index<0||index>=16)throw new IllegalArgumentException("Слот палитры: 0–15");var colors=new ArrayList<>(current.palette());while(colors.size()<=index)colors.add(0xFFFFFFFF);colors.set(index,value.argb());replace(current.withPalette(colors));}
    public void savePreset(String name){replace(current.withPreset(name,current.patch(target)));}
    public void usePreset(String name){var p=current.presets().get(name);if(p==null)throw new IllegalArgumentException("Пресет не найден");replace(current.withPatch(target,p));}
    public void importTheme(AppearanceState imported){var patch=imported.patch(target);if(patch.inherited())patch=imported.global();replace(current.withPatch(target,patch));}
}
