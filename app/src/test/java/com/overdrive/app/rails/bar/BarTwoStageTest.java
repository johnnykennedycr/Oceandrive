package com.overdrive.app.rails.bar;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** The two-stage reveal's pure parts: the covered window, the held-off reveal and the replayed swipe. */
public class BarTwoStageTest {

    @Test
    public void coverBand_growsByBydsBarOnlyWhenCovering() {
        assertEquals(116 + 90, BarTwoStage.coverBand(116, 90, true));
        assertEquals(116, BarTwoStage.coverBand(116, 90, false));
        assertEquals(116, BarTwoStage.coverBand(116, 0, true));
        assertEquals(0, BarTwoStage.coverBand(0, 90, true));
    }

    @Test
    public void coverFit_isTheBandOnlyWhenCovering() {
        assertEquals(116, BarTwoStage.coverFit(116, 90, true));
        assertEquals(0, BarTwoStage.coverFit(116, 90, false));
        assertEquals(0, BarTwoStage.coverFit(116, 0, true));
        assertEquals(0, BarTwoStage.coverFit(0, 90, true));
    }

    @Test
    public void suppressed_untilTheHoldIsOver() {
        assertFalse(BarTwoStage.suppressed(1_000L, 0L));
        assertTrue(BarTwoStage.suppressed(1_000L, 5_000L));
        assertTrue(BarTwoStage.suppressed(4_999L, 5_000L));
        assertFalse(BarTwoStage.suppressed(5_000L, 5_000L));
        assertFalse(BarTwoStage.suppressed(6_000L, 5_000L));
    }

    @Test
    public void swipeUpPath_fromTheBottomEdgeUpPastBydsBar() {
        float[][] rows = BarTwoStage.swipeUpPath(700, 1920, 1080, 36, 90);
        assertEquals(10, rows.length);
        assertEquals(0f, rows[0][0], 0.001f);
        assertEquals(700f, rows[0][1], 0.001f);
        assertEquals(1078f, rows[0][2], 0.001f);
        // Up past the edge strip and BYD's bar, at one x, times rising to the swipe's length.
        assertTrue(rows[9][2] < 1080 - 36 - 90);
        for (int i = 1; i < rows.length; i++) {
            assertEquals(700f, rows[i][1], 0.001f);
            assertTrue(rows[i][0] >= rows[i - 1][0]);
            assertTrue(rows[i][2] <= rows[i - 1][2]);
        }
        assertEquals(160f, rows[9][0], 0.001f);
    }

    @Test
    public void swipeUpPath_xClampedToTheDisplay() {
        assertEquals(0f, BarTwoStage.swipeUpPath(-50, 1920, 1080, 36, 90)[0][1], 0.001f);
        assertEquals(1919f, BarTwoStage.swipeUpPath(5_000, 1920, 1080, 36, 90)[0][1], 0.001f);
    }
}
