package com.overdrive.app.byd;

/**
 * Order and proof for a local (non-DiLink 5) tailgate open, independent of Android and the vendor SDK.
 *
 * <p>Field case (Dolphin GS, DiLink 3, 2026-12-31): {@code voiceCtlBackDoor(1)} returned 0 — accepted —
 * and nothing moved: no latch click, lid still closed. The bodywork {@code BACK_DOOR_TRIGGER} write
 * behind it only ran when the voice call <em>failed</em>, so it never ran at all, and the router
 * reported SUCCESS on the SDK leg and never reached its cloud fallback. An accepted code is therefore
 * not proof on this rail: each method is followed by a bounded read of the lid state, the next method
 * runs when the lid demonstrably stayed closed, and the open only reports success when the lid reads
 * open — or, when the lid state is unreadable throughout, when a method was at least accepted, logged
 * as unconfirmed rather than confirmed. A lid that reads closed after every method reports failure,
 * which is what lets the router's existing cloud leg run.
 */
final class TailgateOpenPolicy {
    static final int STATE_CLOSED = 0;
    static final int STATE_OPEN = 1;
    /**
     * How long an accepted method gets to unlatch the lid before the next method is tried. A latch
     * release flips the lid switch almost at once; a powered lid may beep before it unlatches, so
     * this stays generous — the cost on a car where the first method is a no-op is this delay before
     * the trigger write, and the cost of cutting it short would be firing the trigger at a lid that
     * is already opening.
     */
    static final long CONFIRM_MS = 2_000L;
    static final long CONFIRM_POLL_MS = 200L;

    /** The local open writes, in the order they are tried. */
    enum Method {
        /** SettingDevice.voiceCtlBackDoor(1). */
        VOICE_CTL("voiceCtlBackDoor(1)"),
        /** The same setting as a feature-id write; only when the voice call itself was not accepted. */
        SETTING_FEATURE("SETTING_VOICE_CTRL_BACK_DOOR_SET=1"),
        /** Bodywork BACK_DOOR_TRIGGER=1. */
        BACK_DOOR_TRIGGER("BACK_DOOR_TRIGGER=1");

        final String label;

        Method(String label) {
            this.label = label;
        }
    }

    /** What the lid state read after a method. */
    private enum Landing { OPEN, STILL_CLOSED, UNREADABLE }

    interface Port {
        /** Driving-safety guard for trunk movement, re-read before every write. */
        boolean safetyBlocked();

        /** Issue one method; true when the HAL accepted it. Implementations log the raw result. */
        boolean attempt(Method method);

        /** {@link #STATE_OPEN} / {@link #STATE_CLOSED}; anything else is unreadable. */
        int readTrunkState();

        long elapsedMs();

        void sleep(long millis) throws InterruptedException;

        void log(String message);

        void warn(String message);
    }

    static boolean open(Port port) {
        port.log("openTailgate: trunk state before=" + stateName(port.readTrunkState()));
        boolean anyAccepted = false;
        boolean voiceAccepted = false;
        boolean everStillClosed = false;
        for (Method method : Method.values()) {
            if (method == Method.SETTING_FEATURE && voiceAccepted) continue;
            if (Thread.currentThread().isInterrupted()) {
                port.warn("openTailgate: interrupted before " + method.label + "; not trying it");
                return false;
            }
            if (port.safetyBlocked()) {
                port.warn("openTailgate: driving-safety guard blocks trunk movement before "
                        + method.label + "; not trying it");
                return false;
            }
            boolean accepted;
            try {
                accepted = port.attempt(method);
            } catch (Throwable failure) {
                port.warn("openTailgate: " + method.label + " threw "
                        + failure.getClass().getSimpleName()
                        + (failure.getMessage() != null ? ": " + failure.getMessage() : ""));
                accepted = false;
            }
            anyAccepted |= accepted;
            if (method == Method.VOICE_CTL) voiceAccepted = accepted;
            // A rejected write gets one lid read (it may already be open); an accepted one gets
            // the full window to unlatch before it is judged.
            Landing landing = awaitOpen(port, accepted ? CONFIRM_MS : 0L);
            everStillClosed |= landing == Landing.STILL_CLOSED;
            port.log("openTailgate: method=" + method.label + " accepted=" + accepted
                    + " landing=" + landingName(landing));
            if (landing == Landing.OPEN
                    && (accepted || method == Method.BACK_DOOR_TRIGGER)) {
                port.log("openTailgate: confirmed open by trunk state after " + method.label);
                return true;
            }
            // A rejected write with the lid already reading open still tries the next method: the
            // sensor cannot tell a powered lid ajar from fully open, and the next write is what
            // would continue it. Only the last method settles for the state alone.
        }
        if (anyAccepted && !everStillClosed) {
            // The lid never read closed after an accepted method and no opening was confirmed:
            // the lid state is unreadable on this car, so acceptance is all the evidence there
            // is. Report the send, not an opening —
            // returning failure here would send the router to the cloud leg on top of a lid that
            // may already be moving.
            port.warn("openTailgate: a method was accepted but the trunk state never confirmed "
                    + "the opening and never read closed (unreadable); reporting sent, "
                    + "not confirmed open");
            return true;
        }
        port.warn("openTailgate: no local method opened the trunk (anyAccepted=" + anyAccepted
                + ", lidReadClosed=" + everStillClosed + ")");
        return false;
    }

    /** Poll the lid until it reads open or the window ends; classify what was actually seen. */
    private static Landing awaitOpen(Port port, long windowMs) {
        long deadline = port.elapsedMs() + windowMs;
        boolean sawClosed = false;
        while (true) {
            int state = port.readTrunkState();
            if (state == STATE_OPEN) return Landing.OPEN;
            if (state == STATE_CLOSED) sawClosed = true;
            long remaining = deadline - port.elapsedMs();
            if (remaining <= 0L) break;
            try {
                port.sleep(Math.min(CONFIRM_POLL_MS, remaining));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                port.warn("openTailgate: confirmation interrupted");
                break;
            }
        }
        return sawClosed ? Landing.STILL_CLOSED : Landing.UNREADABLE;
    }

    private static String stateName(int state) {
        if (state == STATE_OPEN) return "open";
        if (state == STATE_CLOSED) return "closed";
        return "unreadable(" + state + ")";
    }

    private static String landingName(Landing landing) {
        switch (landing) {
            case OPEN: return "open";
            case STILL_CLOSED: return "still-closed";
            default: return "unreadable";
        }
    }
}
