package com.overdrive.app.server;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;

/**
 * Loopback helpers for OceanLauncher (own-app callers only, checked by AuthMiddleware): reports
 * which phone projection receiver (Android Auto / CarPlay) currently has a task or activity on the
 * head unit, so the launcher can show it embedded instead of the map card.
 */
public final class LauncherStateApiHandler {

    private static final String[] CARPLAY = {
            "com.byd.carplay.ui", "com.ts.carplay.app"
    };
    private static final String[] ANDROID_AUTO = {
            "com.byd.androidauto", "com.google.android.projection.sink", "com.ts.androidauto.app"
    };

    private LauncherStateApiHandler() {}

    public static boolean handle(String method, String path, String body, OutputStream out) throws Exception {
        int q = path.indexOf('?');
        String pathOnly = q >= 0 ? path.substring(0, q) : path;
        if (pathOnly.equals("/api/launcher/projection") && method.equals("GET")) {
            JSONObject r = new JSONObject();
            r.put("success", true);
            r.put("projection", detectProjection());
            HttpResponse.sendJson(out, r.toString());
            return true;
        }
        if (pathOnly.equals("/api/launcher/weather") && method.equals("GET")) {
            JSONObject r = new JSONObject();
            r.put("success", true);
            double lat = Double.NaN, lon = Double.NaN;
            boolean hasLoc = false;
            try {
                com.overdrive.app.monitor.GpsMonitor gps = com.overdrive.app.monitor.GpsMonitor.getInstance();
                if (gps != null && gps.hasLocation()) {
                    lat = gps.getLatitude();
                    lon = gps.getLongitude();
                    hasLoc = lat >= -90 && lat <= 90 && lon >= -180 && lon <= 180
                            && !(lat == 0 && lon == 0);
                }
            } catch (Throwable ignored) {}
            r.put("hasLocation", hasLoc);
            if (hasLoc) {
                try {
                    com.overdrive.app.weather.WeatherTemperature.refreshForWidget(lat, lon, true);
                } catch (Throwable ignored) {}
            }
            try {
                com.overdrive.app.weather.WeatherForecast f =
                        com.overdrive.app.weather.WeatherTemperature.getCachedForecast();
                r.put("forecast", f != null ? f.toJson() : JSONObject.NULL);
            } catch (Throwable t) {
                r.put("forecast", JSONObject.NULL);
            }
            try {
                com.overdrive.app.weather.WeatherAir a =
                        com.overdrive.app.weather.WeatherTemperature.getCachedAir();
                r.put("air", a != null ? a.toJson() : JSONObject.NULL);
            } catch (Throwable t) {
                r.put("air", JSONObject.NULL);
            }
            try {
                r.put("status", com.overdrive.app.weather.WeatherTemperature.widgetStatus(hasLoc));
            } catch (Throwable t) {
                r.put("status", 4);
            }
            HttpResponse.sendJson(out, r.toString());
            return true;
        }
        if (pathOnly.equals("/api/launcher/vehicle") && method.equals("GET")) {
            JSONObject r = new JSONObject();
            r.put("success", true);
            try {
                com.overdrive.app.byd.BydVehicleData vd =
                        com.overdrive.app.byd.BydDataCollector.getInstance().getData();
                if (vd != null) {
                    if (!Double.isNaN(vd.steeringAngleDegrees)) r.put("steeringDeg", vd.steeringAngleDegrees);
                    if (vd.brakePercent != com.overdrive.app.byd.BydVehicleData.UNAVAILABLE)
                        r.put("brakePct", vd.brakePercent);
                    if (vd.accelPercent != com.overdrive.app.byd.BydVehicleData.UNAVAILABLE)
                        r.put("accelPct", vd.accelPercent);
                }
                com.overdrive.app.monitor.GpsMonitor gps = com.overdrive.app.monitor.GpsMonitor.getInstance();
                JSONObject loc = gps.getLocationJson();
                if (loc != null) {
                    if (loc.has("lat")) r.put("lat", loc.optDouble("lat"));
                    if (loc.has("lng")) r.put("lng", loc.optDouble("lng"));
                    if (loc.has("heading")) r.put("heading", loc.optDouble("heading"));
                    if (loc.has("speed")) r.put("speed", loc.optDouble("speed"));
                }
            } catch (Throwable t) {
                r.put("success", false);
            }
            HttpResponse.sendJson(out, r.toString());
            return true;
        }
        return false;
    }

    private static String detectProjection() {
        String out = run("dumpsys activity activities 2>/dev/null | grep -E "
                + "'com\\.byd\\.carplay\\.ui|com\\.byd\\.androidauto|com\\.google\\.android\\.projection\\.sink"
                + "|com\\.ts\\.carplay\\.app|com\\.ts\\.androidauto\\.app' | head -n 120");
        if (out == null || out.isEmpty()) return "none";
        boolean cp = matchesTask(out, CARPLAY);
        boolean aa = matchesTask(out, ANDROID_AUTO);
        if (cp) return "carplay";
        if (aa) return "androidauto";
        return "none";
    }

    private static boolean matchesTask(String dump, String[] pkgs) {
        for (String line : dump.split("\n")) {
            boolean activityLine = line.contains("ActivityRecord{") || line.contains("Task{")
                    || line.contains("ResumedActivity") || line.contains("mFocusedApp")
                    || line.contains("mCurrentFocus") || line.contains("realActivity=");
            if (!activityLine) continue;
            for (String pkg : pkgs) {
                if (line.contains(pkg)) return true;
            }
        }
        return false;
    }

    private static String run(String cmd) {
        Process p = null;
        try {
            p = Runtime.getRuntime().exec(new String[]{"sh", "-c", cmd});
            StringBuilder sb = new StringBuilder();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                String line;
                int n = 0;
                while ((line = r.readLine()) != null && n++ < 120) sb.append(line).append('\n');
            }
            p.waitFor();
            return sb.toString();
        } catch (Exception e) {
            return null;
        } finally {
            if (p != null) p.destroy();
        }
    }
}
