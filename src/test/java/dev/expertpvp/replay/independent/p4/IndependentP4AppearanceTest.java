package dev.expertpvp.replay.independent.p4;

import dev.expertpvp.appearance.*;
import dev.expertpvp.appearance.AppearanceState.*;
import dev.expertpvp.config.ClientConfig;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

final class IndependentP4AppearanceTest {
    private static final String WINDOW="review", WIDGET="accuracy", SERVER="qa.invalid";
    private static AppearanceTarget at(AppearanceTarget.Scope scope,String key,String server) { return new AppearanceTarget(scope,key,server); }
    private static AppearanceState put(AppearanceState state,AppearanceTarget target,int color) { return state.withPatch(target,Patch.empty().color(Token.ACCENT1,color)); }
    private static int resolved(AppearanceState state,String server,String window,String widget) { return ThemeEngine.resolve(state,new ClientConfig(),server,window,widget).color(Token.ACCENT1); }

    @Test void theme01_keepsAllThreeLiteralLegacyThemeIds() {
        assertEquals(List.of("EXPERT_GLASS","MINIMAL","CLASSIC"),Arrays.stream(ClientConfig.Theme.values()).map(Enum::name).toList());
    }

    @Test void theme01_04_namespacedHudWidgetPreservesLegacySpecificThemeWithoutChangingGlobal() {
        var legacy=new ClientConfig();legacy.theme=ClientConfig.Theme.CLASSIC;
        legacy.widgets.get("health").theme=ClientConfig.Theme.MINIMAL;
        var resolved=ThemeEngine.resolve(AppearanceState.defaults(),legacy,null,"hud","hud.health");
        assertEquals(ClientConfig.Theme.MINIMAL,resolved.theme());
        assertEquals(ClientConfig.Theme.CLASSIC,ThemeEngine.resolve(AppearanceState.defaults(),legacy,null,"review",null).theme());
        assertEquals(ClientConfig.Theme.CLASSIC,legacy.theme);
    }

    @Test void theme02_03_04_scopedPrecedenceIsGlobalServerWindowServerWindowWidgetServerWidget() {
        var state=put(AppearanceState.defaults(),AppearanceTarget.global(),0xFF110000);
        state=put(state,at(AppearanceTarget.Scope.GLOBAL,"global",SERVER),0xFF220000);
        state=put(state,at(AppearanceTarget.Scope.WINDOW,WINDOW,null),0xFF330000);
        state=put(state,at(AppearanceTarget.Scope.WINDOW,WINDOW,SERVER),0xFF440000);
        state=put(state,at(AppearanceTarget.Scope.WIDGET,WIDGET,null),0xFF550000);
        state=put(state,at(AppearanceTarget.Scope.WIDGET,WIDGET,SERVER),0xFF660000);
        assertEquals(0xFF110000,resolved(state,null,null,null));
        assertEquals(0xFF220000,resolved(state,SERVER,null,null));
        assertEquals(0xFF330000,resolved(state,null,WINDOW,null));
        assertEquals(0xFF440000,resolved(state,SERVER,WINDOW,null));
        assertEquals(0xFF550000,resolved(state,null,WINDOW,WIDGET));
        assertEquals(0xFF660000,resolved(state,SERVER,WINDOW,WIDGET));
        assertEquals(0xFF220000,resolved(state,SERVER,"settings","other"));
    }

    @Test void theme10_11_undoRedoAndResetRevealParentInsteadOfCopyingItsColor() {
        var widget=at(AppearanceTarget.Scope.WIDGET,WIDGET,null);
        var state=put(AppearanceState.defaults(),AppearanceTarget.global(),0xFF112233);
        state=put(state,at(AppearanceTarget.Scope.WINDOW,WINDOW,null),0xFF445566);
        var editor=new AppearanceEditor(state,widget);
        editor.color(Token.ACCENT1,new ThemeColor(170,187,204,128));
        var edited=editor.state();
        assertEquals(0x80AABBCC,resolved(edited,null,WINDOW,WIDGET));
        editor.reset(); assertTrue(editor.state().patch(widget).inherited());
        assertEquals(0xFF445566,resolved(editor.state(),null,WINDOW,WIDGET));
        editor.undo(); assertEquals(edited,editor.state());
        editor.redo(); assertTrue(editor.state().patch(widget).inherited());
        editor.undo(); editor.undo(); assertEquals(state,editor.state());
        assertEquals(0xFF112233,resolved(editor.initial(),null,null,null));
    }

    @Test void theme09_gradientStrictEndpointsAndStopOrderingAreIndependentOfSerialization() {
        List<GradientStop> expected=List.of(new GradientStop(0,0x00FF0000),new GradientStop(.25,0x8000FF00),new GradientStop(1,0xFF0000FF));
        var editor=new AppearanceEditor(AppearanceState.defaults(),AppearanceTarget.global());
        editor.gradient(expected);
        assertEquals(expected,editor.state().global().gradient());
        for(List<GradientStop> invalid:List.of(List.of(new GradientStop(0,1)),List.of(new GradientStop(.1,1),new GradientStop(1,2)),List.of(new GradientStop(0,1),new GradientStop(.5,2),new GradientStop(.5,3),new GradientStop(1,4))))
            assertThrows(IllegalArgumentException.class,()->editor.gradient(invalid));
        assertEquals(expected,editor.state().global().gradient());
    }

    @Test void theme09_literalGradientSamplesUseStraightAlphaSrgbRatherThanLinearOrPremultipliedColors() {
        var stops=List.of(new GradientStop(0,0x00FF0000),new GradientStop(.25,0x8000FF00),new GradientStop(1,0xFF0000FF));
        assertEquals(new ThemeColor(255,0,0,0),ThemeEngine.sampleGradient(stops,0));
        assertEquals(new ThemeColor(128,128,0,64),ThemeEngine.sampleGradient(stops,.125));
        assertEquals(new ThemeColor(0,128,128,192),ThemeEngine.sampleGradient(stops,.625));
        assertEquals(new ThemeColor(0,0,255,255),ThemeEngine.sampleGradient(stops,1));
    }

    @Test void theme12_corruptClosedJsonCannotPartiallyMutateACommittedTheme() {
        var state=put(AppearanceState.defaults(),AppearanceTarget.global(),0x80123456);
        String valid=AppearanceCodec.encode(state);
        for(String invalid:List.of(valid.replace("\"schemaVersion\": 1","\"schemaVersion\": 999"),valid.replaceFirst("\\{","{\"schemaVersion\":1,"),valid.replace("#12345680","#１２３４５６80"),valid+"{}"," ".repeat(AppearanceCodec.MAX_BYTES+1)))
            assertThrows(IllegalArgumentException.class,()->AppearanceCodec.decode(invalid));
        assertEquals(0x80123456,state.global().colors().get(Token.ACCENT1));
        assertEquals(state,AppearanceCodec.decode(valid));
    }

    @Test void theme14_reducedMotionSuppressesDecorationDurationButDoesNotRewriteColors() {
        var state=put(AppearanceState.defaults(),AppearanceTarget.global(),0xFF123456).withMotion(true,true);
        var tokens=ThemeEngine.resolve(state,new ClientConfig(),null,WINDOW,null);
        assertTrue(tokens.reducedMotion()); assertEquals(0,tokens.durationMs());
        assertEquals(0xFF123456,tokens.color(Token.ACCENT1));
    }
}
