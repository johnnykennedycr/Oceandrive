package com.overdrive.app.rails.bar;

import androidx.annotation.NonNull;

/**
 * The two-stage reveal over a full-screen app ({@code BarContract.VERSION_SHOW_ORIGINAL}), the pure parts: how tall
 * the bottom band's window grows while our bar is revealed so it covers BYD's bar sliding in with the same edge
 * swipe, how long our own edge reveal stays held off once BYD's bar was asked for instead, and the upward edge swipe
 * replayed to the system for that. {@link BarHost} gathers the inputs and does the work.
 */
final class BarTwoStage {
    private BarTwoStage() {}

    /**
     * Once BYD's bar was asked for (the second swipe), how long a swipe from the edge reveals nothing of ours: the
     * replayed swipe itself, and the moment BYD's bar shows for, must not bring ours back with it.
     */
    static final long SUPPRESS_MS = 4_000L;
    /** After our bar hid, how long before the replayed swipe goes down (its window shrinks to the edge strip first). */
    static final long SETTLE_MS = 200L;

    private static final int MOVES = 8;
    private static final float SWIPE_MS = 160f;

    /** Whether the reveal is held off at {@code now} (uptime ms) by a hold until {@code until}; 0: no hold. */
    static boolean suppressed(long now, long until) {
        return until > 0L && now < until;
    }

    /**
     * The bottom band window's height while our bar is revealed over a full-screen app: the band plus BYD's bar's
     * height above it, so the window (our ground above the bar, {@code BarState.fitPx} the band) covers BYD's bar
     * wherever the system slides it in with the revealing swipe. The band alone when the cover doesn't apply
     * ({@code cover} false) or BYD's bar's height is unknown.
     */
    static int coverBand(int band, int bydBarPx, boolean cover) {
        return cover && band > 0 && bydBarPx > 0 ? band + bydBarPx : band;
    }

    /** How tall our bar itself is drawn at the covered window's bottom: the band, or 0 for its whole window. */
    static int coverFit(int band, int bydBarPx, boolean cover) {
        return cover && band > 0 && bydBarPx > 0 ? band : 0;
    }

    /**
     * The replayed upward swipe from the bottom edge, rows of {t ms, x, y}: down at x just above the display's
     * bottom edge, {@value #MOVES} moves up past the edge strip and BYD's bar over 160 ms, and up there. The system
     * reads it as the edge swipe that shows its hidden navigation bar for a moment.
     */
    @NonNull
    static float[][] swipeUpPath(int x, int displayW, int displayH, int edgePx, int bydBarPx) {
        float px = displayW > 0 ? Math.max(0, Math.min(x, displayW - 1)) : Math.max(0, x);
        float y0 = Math.max(0f, displayH - 2f);
        float rise = Math.max(edgePx, 0) + Math.max(bydBarPx, 0) + 48f;
        float y1 = Math.max(0f, y0 - rise);
        float[][] rows = new float[MOVES + 2][];
        rows[0] = new float[] {0f, px, y0};
        for (int i = 1; i <= MOVES; i++) {
            rows[i] = new float[] {SWIPE_MS * i / MOVES, px, y0 + (y1 - y0) * i / MOVES};
        }
        rows[MOVES + 1] = new float[] {SWIPE_MS, px, y1};
        return rows;
    }
}
