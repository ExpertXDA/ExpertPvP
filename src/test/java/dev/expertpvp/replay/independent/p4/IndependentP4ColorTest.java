package dev.expertpvp.replay.independent.p4;

import dev.expertpvp.appearance.*;
import dev.expertpvp.appearance.AppearanceState.*;
import dev.expertpvp.config.ClientConfig;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Literal sRGB/WCAG/HSV expected values, never a production conversion roundtrip oracle. */
final class IndependentP4ColorTest {
    @Test void theme05_06_literalHsvSectorAndHalfByteVectors() {
        int[][] rgb = {{255,0,0},{255,255,0},{0,255,0},{0,255,255},{0,0,255},{255,0,255}};
        for (int sector = 0; sector < 6; sector++) {
            int[] v = rgb[sector];
            assertEquals(new ThemeColor(v[0],v[1],v[2],73), ThemeColor.hsv(sector*60,1,1,73));
        }
        assertEquals(new ThemeColor(255,128,0,255), ThemeColor.hsv(30,1,1,255));
        assertEquals(new ThemeColor(255,0,0,255), ThemeColor.hsv(360,1,1,255));
        assertEquals(new ThemeColor(128,128,128,0), ThemeColor.hsv(217,0,.5,0));
        assertEquals(new ThemeColor(0,0,0,255), ThemeColor.hsv(93,1,0,255));
        assertThrows(IllegalArgumentException.class,()->ThemeColor.hsv(Double.NaN,1,1,255));
        assertThrows(IllegalArgumentException.class,()->ThemeColor.hsv(0,-.01,1,255));
        assertThrows(IllegalArgumentException.class,()->ThemeColor.hsv(0,1,1.01,255));
    }

    @Test void theme06_literalRgbToHsvDoesNotLoseAchromaticOrWrapSectors() {
        var blue = new ThemeColor(0,0,255,8).toHsv();
        assertEquals(240,blue.hue()); assertEquals(1,blue.saturation()); assertEquals(1,blue.value());
        var gray = new ThemeColor(128,128,128,128).toHsv();
        assertEquals(0,gray.hue()); assertEquals(0,gray.saturation()); assertEquals(128d/255,gray.value());
        var magenta = new ThemeColor(255,0,128,255).toHsv();
        assertEquals(329.88235294117646,magenta.hue(),1e-12);
        assertThrows(IllegalArgumentException.class,()->new ThemeColor(-1,0,0,255));
        assertThrows(IllegalArgumentException.class,()->new ThemeColor(0,256,0,255));
    }

    @Test void theme07_cssHexIsRgbaWhileGpuIntegerIsArgb() {
        assertEquals(new ThemeColor(18,52,86,255),ThemeColor.parseHex("#123456"));
        var color = ThemeColor.parseHex("#12345680");
        assertEquals(new ThemeColor(18,52,86,128),color);
        assertEquals(0x80123456,color.argb());
        assertEquals("#12345680",color.hex());
        assertEquals(new ThemeColor(171,205,239,1),ThemeColor.parseHex("#abcdef01"));
        assertEquals(new ThemeColor(128,0,127,255),new ThemeColor(255,0,0,128).over(new ThemeColor(0,0,255,255)));
        assertEquals(new ThemeColor(0,0,0,0),new ThemeColor(255,0,0,0).over(new ThemeColor(0,255,0,0)));
    }

    @Test void theme08_invalidHexCannotCommitAColorOrModifyImmutablePreviousValue() {
        ThemeColor committed = new ThemeColor(18,52,86,128);
        for (String text : List.of("123456","#12345","#1234567","#123456789","#12345G","#１２３４５６","#123456  "," #123456"))
            assertThrows(IllegalArgumentException.class,()->ThemeColor.parseHex(text),text);
        assertEquals(0x80123456,committed.argb());
    }

    @Test void theme13_independentWcagVectorsWarnWithoutChangingChosenColors() {
        var white = new ThemeColor(255,255,255,255); var black = new ThemeColor(0,0,0,255);
        assertEquals(21,ThemeColor.contrast(black,white,white),1e-12);
        assertEquals(1,ThemeColor.contrast(black,black,white),1e-12);
        assertEquals(1,ThemeColor.contrast(new ThemeColor(0,0,0,0),white,white),1e-12);
        assertEquals(4.478089453577214,ThemeColor.contrast(new ThemeColor(119,119,119,255),white,white),1e-12);
        assertEquals(4.542224959605253,ThemeColor.contrast(new ThemeColor(118,118,118,255),white,white),1e-12);
        var state = AppearanceState.defaults().withPatch(AppearanceTarget.global(),Patch.empty()
            .color(Token.TEXT_PRIMARY,0xFF777777).color(Token.SURFACE,0xFFFFFFFF).color(Token.BACKGROUND,0xFFFFFFFF));
        var tokens = ThemeEngine.resolve(state,new ClientConfig(),null,"review",null);
        assertTrue(tokens.lowContrast()); assertEquals(0xFF777777,tokens.color(Token.TEXT_PRIMARY));
    }
}
