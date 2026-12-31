package com.overdrive.app.byd;

import static com.overdrive.app.config.SourceTextForTest.body;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import com.overdrive.app.byd.bodywork.BodyworkConstants;

import org.junit.After;
import org.junit.Test;

/**
 * The local tailgate open after the Dolphin GS field case: voiceCtlBackDoor(1) accepted and moved
 * nothing, so BACK_DOOR_TRIGGER — previously behind a failure that never came — must run when the
 * lid demonstrably stayed closed, and success must come from the lid state, not the accepted code.
 */
public class TailgateOpenPolicyTest {
    private static final int UNREADABLE = Integer.MIN_VALUE;

    @After public void clearInterrupt() { Thread.interrupted(); }

    /** A parked car whose lid unlatches {@code lagMs} after a method that actually works. */
    private static final class Car implements TailgateOpenPolicy.Port {
        long now = 10_000L;
        int lid = TailgateOpenPolicy.STATE_CLOSED;
        long opensAt = Long.MAX_VALUE;
        boolean readable = true;
        boolean safetyBlocked;
        /** Safety guard that trips once the voice method has been tried. */
        boolean blockAfterVoice;
        long lagMs = 300L;
        final List<TailgateOpenPolicy.Method> attempts = new ArrayList<>();
        final List<String> logs = new ArrayList<>();
        final List<String> warns = new ArrayList<>();
        /** Methods the HAL accepts; acceptance alone does not move the lid. */
        final List<TailgateOpenPolicy.Method> accepted = new ArrayList<>(
                Arrays.asList(TailgateOpenPolicy.Method.values()));
        /** Methods that physically unlatch the lid. */
        final List<TailgateOpenPolicy.Method> works = new ArrayList<>();

        public boolean safetyBlocked() { return safetyBlocked; }

        public boolean attempt(TailgateOpenPolicy.Method method) {
            attempts.add(method);
            if (method == TailgateOpenPolicy.Method.VOICE_CTL && blockAfterVoice) {
                safetyBlocked = true;
            }
            if (works.contains(method)) opensAt = Math.min(opensAt, now + lagMs);
            return accepted.contains(method);
        }

        public int readTrunkState() {
            if (now >= opensAt) lid = TailgateOpenPolicy.STATE_OPEN;
            return readable ? lid : UNREADABLE;
        }

        public long elapsedMs() { return now; }

        public void sleep(long millis) { now += millis; }

        public void log(String message) { logs.add(message); }

        public void warn(String message) { warns.add(message); }

        boolean logged(String fragment) {
            for (String line : logs) if (line.contains(fragment)) return true;
            for (String line : warns) if (line.contains(fragment)) return true;
            return false;
        }
    }

    @Test
    public void acceptedVoiceThatMovesNothingFallsThroughToTheTrigger() {
        // Johnny's car: voice accepted, no click, lid closed; the trigger is the write that works.
        Car car = new Car();
        car.works.add(TailgateOpenPolicy.Method.BACK_DOOR_TRIGGER);
        assertTrue(TailgateOpenPolicy.open(car));
        assertEquals(
                Arrays.asList(TailgateOpenPolicy.Method.VOICE_CTL,
                        TailgateOpenPolicy.Method.BACK_DOOR_TRIGGER),
                car.attempts);
        assertTrue(car.logs.toString(),
                car.logged("method=voiceCtlBackDoor(1) accepted=true landing=still-closed"));
        assertTrue(car.logs.toString(),
                car.logged("confirmed open by trunk state after BACK_DOOR_TRIGGER=1"));
    }

    @Test
    public void workingVoiceNeverReachesTheTrigger() {
        Car car = new Car();
        car.works.add(TailgateOpenPolicy.Method.VOICE_CTL);
        assertTrue(TailgateOpenPolicy.open(car));
        assertEquals(Arrays.asList(TailgateOpenPolicy.Method.VOICE_CTL), car.attempts);
        assertTrue(car.logs.toString(),
                car.logged("confirmed open by trunk state after voiceCtlBackDoor(1)"));
    }

    @Test
    public void slowUnlatchInsideTheWindowStillCountsAsTheVoiceMethod() {
        Car car = new Car();
        car.lagMs = TailgateOpenPolicy.CONFIRM_MS - 200L;
        car.works.add(TailgateOpenPolicy.Method.VOICE_CTL);
        assertTrue(TailgateOpenPolicy.open(car));
        assertEquals(Arrays.asList(TailgateOpenPolicy.Method.VOICE_CTL), car.attempts);
    }

    @Test
    public void rejectedVoiceTriesItsFeatureFormBeforeTheTrigger() {
        Car car = new Car();
        car.accepted.remove(TailgateOpenPolicy.Method.VOICE_CTL);
        car.works.add(TailgateOpenPolicy.Method.SETTING_FEATURE);
        assertTrue(TailgateOpenPolicy.open(car));
        assertEquals(
                Arrays.asList(TailgateOpenPolicy.Method.VOICE_CTL,
                        TailgateOpenPolicy.Method.SETTING_FEATURE),
                car.attempts);
    }

    @Test
    public void acceptedMethodsWithTheLidStillClosedReportFailure() {
        // The honest failure is what lets the router run its existing cloud leg instead of
        // reporting SUCCESS on a lid that never moved.
        Car car = new Car();
        assertFalse(TailgateOpenPolicy.open(car));
        assertEquals(
                Arrays.asList(TailgateOpenPolicy.Method.VOICE_CTL,
                        TailgateOpenPolicy.Method.BACK_DOOR_TRIGGER),
                car.attempts);
        assertTrue(car.warns.toString(), car.logged("no local method opened the trunk"));
    }

    @Test
    public void unreadableLidStateReportsSentNotConfirmed() {
        Car car = new Car();
        car.readable = false;
        assertTrue(TailgateOpenPolicy.open(car));
        assertEquals(
                Arrays.asList(TailgateOpenPolicy.Method.VOICE_CTL,
                        TailgateOpenPolicy.Method.BACK_DOOR_TRIGGER),
                car.attempts);
        assertTrue(car.warns.toString(), car.logged("not confirmed open"));
        assertFalse(car.logs.toString(), car.logged("confirmed open by trunk state"));
    }

    @Test
    public void closedEvidenceIsNotUndoneByALaterUnreadableRead() {
        Car car = new Car();
        car.accepted.remove(TailgateOpenPolicy.Method.BACK_DOOR_TRIGGER);
        // Voice accepted, lid read closed through its window; then the sensor dies and the
        // trigger is rejected. That is a failure, not an unconfirmed send.
        TailgateOpenPolicy.Port port = new TailgateOpenPolicy.Port() {
            public boolean safetyBlocked() { return car.safetyBlocked(); }
            public boolean attempt(TailgateOpenPolicy.Method method) {
                boolean accepted = car.attempt(method);
                if (method == TailgateOpenPolicy.Method.BACK_DOOR_TRIGGER) car.readable = false;
                return accepted;
            }
            public int readTrunkState() { return car.readTrunkState(); }
            public long elapsedMs() { return car.elapsedMs(); }
            public void sleep(long millis) { car.sleep(millis); }
            public void log(String message) { car.log(message); }
            public void warn(String message) { car.warn(message); }
        };
        assertFalse(TailgateOpenPolicy.open(port));
        assertTrue(car.warns.toString(), car.logged("no local method opened the trunk"));
    }

    @Test
    public void noMethodAcceptedReportsFailure() {
        Car car = new Car();
        car.accepted.clear();
        assertFalse(TailgateOpenPolicy.open(car));
        assertEquals(Arrays.asList(TailgateOpenPolicy.Method.values()), car.attempts);
    }

    @Test
    public void alreadyOpenLidConfirmsOnTheFirstAcceptedMethod() {
        Car car = new Car();
        car.lid = TailgateOpenPolicy.STATE_OPEN;
        assertTrue(TailgateOpenPolicy.open(car));
        assertEquals(Arrays.asList(TailgateOpenPolicy.Method.VOICE_CTL), car.attempts);
        assertTrue(car.logs.toString(), car.logged("trunk state before=open"));
    }

    @Test
    public void rejectedWriteWithTheLidAjarStillTriesTheNextMethod() {
        // The sensor cannot tell ajar from fully open, so a rejected write does not settle for
        // the state while another method could continue a powered lid.
        Car car = new Car();
        car.lid = TailgateOpenPolicy.STATE_OPEN;
        car.accepted.remove(TailgateOpenPolicy.Method.VOICE_CTL);
        assertTrue(TailgateOpenPolicy.open(car));
        assertEquals(
                Arrays.asList(TailgateOpenPolicy.Method.VOICE_CTL,
                        TailgateOpenPolicy.Method.SETTING_FEATURE),
                car.attempts);
    }

    @Test
    public void safetyGuardBlocksBeforeAnyWriteAndBetweenMethods() {
        Car blocked = new Car();
        blocked.safetyBlocked = true;
        assertFalse(TailgateOpenPolicy.open(blocked));
        assertTrue(blocked.attempts.isEmpty());

        Car trips = new Car();
        trips.blockAfterVoice = true;
        assertFalse(TailgateOpenPolicy.open(trips));
        assertEquals(Arrays.asList(TailgateOpenPolicy.Method.VOICE_CTL), trips.attempts);
        assertTrue(trips.warns.toString(), trips.logged("driving-safety guard blocks"));
    }

    @Test
    public void collectorWiresThePolicyAndKeepsDiLink5OnItsOwnRail() throws Exception {
        // The policy's pure state values are the bodywork read's values.
        assertEquals(BodyworkConstants.STATE_OPEN, TailgateOpenPolicy.STATE_OPEN);
        assertEquals(BodyworkConstants.STATE_CLOSED, TailgateOpenPolicy.STATE_CLOSED);
        String collector = read("app/src/main/java/com/overdrive/app/byd/BydDataCollector.java");
        String open = body(collector, "public boolean openTailgate()");
        int diLink5 = open.indexOf("diLink5BackDoorCommand(1, \"open\")");
        int policy = open.indexOf("TailgateOpenPolicy.open(");
        assertTrue(open, diLink5 >= 0 && policy > diLink5);
        assertTrue(open, open.contains("\"voiceCtlBackDoor\""));
        assertTrue(open, open.contains("BydFeatureIds.SETTING_VOICE_CTRL_BACK_DOOR_SET"));
        assertTrue(open, open.contains("BydFeatureIds.BODY_BACK_DOOR_TRIGGER"));
        assertTrue(open, open.contains("sendSetCommandRaw"));
        assertTrue(open, open.contains("readDoorOpenState(BodyworkConstants.AREA_TRUNK"));
        assertTrue(open, open.contains("drivingSafetyBlocked(DrivingSafetyGuard.GUARD_TRUNK)"));
        // Close/stop are untouched by this change.
        String close = body(collector, "public boolean closeTailgate()");
        assertTrue(close, close.contains("diLink5BackDoorCommand(3, \"close\")"));
    }

    @Test
    public void routerKeepsTheUnlockedOnlyLocalLegAndCloudFallback() throws Exception {
        String router = read(
                "app/src/main/java/com/overdrive/app/byd/routing/VehicleCommandRouter.java");
        String serialized = body(router, "private CommandResult executeTrunkOpenSerialized(");
        assertTrue(serialized,
                serialized.contains("lockState == BydDataCollector.DOOR_STATE_UNLOCK"));
        assertTrue(serialized, serialized.contains("invokeTailgateOpen(command, stopGeneration)"));
        assertTrue(serialized, serialized.contains("completeTrunkOpenAttempt("));
        String complete = body(router, "CommandResult completeTrunkOpenAttempt(");
        assertTrue(complete, complete.contains("if (local.success)"));
        assertTrue(complete, complete.contains("cloudDispatch.call()"));
    }

    private static String read(String path) throws Exception {
        // Unit tests run from the app module dir; the paths above are repo-root relative.
        Path current = Paths.get(System.getProperty("user.dir")).toAbsolutePath();
        for (int depth = 0; depth < 6 && current != null; depth++, current = current.getParent()) {
            Path candidate = current.resolve(path);
            if (Files.isRegularFile(candidate)) {
                return new String(Files.readAllBytes(candidate), StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("Missing " + path);
    }
}
