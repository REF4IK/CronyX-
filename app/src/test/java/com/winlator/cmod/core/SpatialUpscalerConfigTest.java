package com.winlator.cmod.core;

import com.winlator.cmod.container.Container;
import com.winlator.cmod.renderer.ViewTransformation;
import org.junit.Test;
import static org.junit.Assert.*;
import static com.winlator.cmod.core.SpatialUpscalerConfig.*;

public class SpatialUpscalerConfigTest {
    @Test public void savedModesRoundTripAndRemovedModeIsOff() {
        assertEquals(MODE_OFF, parseMode("lanczos2"));
        assertEquals(MODE_OFF, parseMode(null));
        assertEquals(MODE_OFF, parseMode("5"));
        assertEquals(MODE_RCAS, parseMode("rcas"));
        for (String removed : new String[]{"integer", "integer_fit", "nearest"})
            assertEquals(MODE_OFF, parseMode(removed));
        for (int i = 7; i <= 9; ++i) assertEquals(MODE_OFF, normalizeMode(i));
        for (int i = MODE_OFF; i <= MODE_CAS; ++i)
            assertEquals(i, parseMode(serializeMode(i)));
    }

    @Test public void fitUsesAvailableHeightBetweenIntegerSteps() {
        ViewTransformation t = new ViewTransformation();
        t.update(2800, 1260, 1280, 720, Container.FULLSCREEN_INTEGER);
        assertEquals(1280, t.viewWidth);
        assertEquals(720, t.viewHeight);
        t.update(2800, 1260, 1280, 720, Container.FULLSCREEN_FIT);
        assertEquals(2240, t.viewWidth);
        assertEquals(1260, t.viewHeight);
        assertEquals(280, t.viewOffsetX);
        assertEquals(640f, (1400 - t.viewOffsetX) / t.aspect, 0.001f);
    }
}
