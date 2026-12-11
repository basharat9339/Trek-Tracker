package com.basharat.trektracker;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.Writer;
import java.util.ArrayList;
import java.util.List;

/**
 * Trek Tracker — developed by Basharat Ahmad Hassan.
 *
 * Holds the trek being recorded. Every point is written to active.jsonl the moment it
 * arrives, so if Android kills the app or the battery dies, nothing recorded is lost.
 */
public final class Recorder {

    public static final int IDLE = 0, RECORDING = 1, PAUSED = 2;

    private static Recorder inst;

    public static synchronized Recorder get(Context c) {
        if (inst == null) inst = new Recorder(c.getApplicationContext());
        return inst;
    }

    private final Context ctx;
    private final File activeFile;

    public int state = IDLE;
    public long startTime = 0, pausedTotal = 0, pauseStart = 0;
    public int intervalSec = 5;
    public boolean baroUsed = false;

    public final List<double[]> pts = new ArrayList<>();   // lat, lon, alt, time, acc
    public final List<JSONObject> wps = new ArrayList<>();

    public double dist = 0, climb = 0, descent = 0;
    public double maxAlt = Double.NaN, minAlt = Double.NaN, curAlt = Double.NaN;
    private double refAlt = Double.NaN;
    public long steps = -1;
    public double lastLat = Double.NaN, lastLon = Double.NaN, lastAcc = Double.NaN;
    public long lastFixTime = 0;
    public float speed = 0;

    private Writer out;

    private Recorder(Context c) {
        ctx = c;
        activeFile = new File(c.getFilesDir(), "active.jsonl");
    }

    public boolean hasUnfinished() { return state == IDLE && activeFile.exists() && activeFile.length() > 0; }

    // ---------- control ----------

    public synchronized void start(int interval, boolean hasBaro) {
        reset();
        intervalSec = interval;
        baroUsed = hasBaro;
        startTime = System.currentTimeMillis();
        state = RECORDING;
        try {
            out = new FileWriter(activeFile, false);
            JSONObject h = new JSONObject();
            h.put("start", startTime);
            h.put("interval", interval);
            h.put("baro", hasBaro);
            line(h);
        } catch (Exception ignored) { }
    }

    public synchronized void pause() {
        if (state != RECORDING) return;
        state = PAUSED;
        pauseStart = System.currentTimeMillis();
        event("pause", pauseStart);
    }

    public synchronized void resume() {
        if (state != PAUSED) return;
        long now = System.currentTimeMillis();
        pausedTotal += now - pauseStart;
        pauseStart = 0;
        state = RECORDING;
        refAlt = Double.NaN;
        event("resume", now);
    }

    public synchronized void setSteps(long s) {
        steps = s;
    }

    public long movingMs() {
        if (startTime == 0) return 0;
        long now = state == PAUSED ? pauseStart : System.currentTimeMillis();
        return Math.max(0, now - startTime - pausedTotal);
    }

    /** Called for every GPS fix while a trek is open. alt is the best altitude (barometer-fused). */
    public synchronized void addFix(double lat, double lon, double alt, double acc, long t, float spd) {
        lastLat = lat; lastLon = lon; lastAcc = acc; lastFixTime = t; speed = spd;
        if (!Double.isNaN(alt)) curAlt = alt;
        if (state != RECORDING) return;
        if (acc > 35) return;                          // too inaccurate to keep
        double[] prev = pts.isEmpty() ? null : pts.get(pts.size() - 1);
        double d = prev == null ? 0 : haversine(prev[0], prev[1], lat, lon);
        boolean keep = prev == null || d >= Math.max(4, acc * 0.5) || (t - (long) prev[3]) > 60000;
        if (!keep) { altitude(alt); return; }
        if (prev != null && d < 2000) dist += d;       // ignore impossible jumps
        altitude(alt);
        double[] p = {lat, lon, alt, t, acc};
        pts.add(p);
        try {
            JSONObject o = new JSONObject();
            JSONArray a = new JSONArray();
            a.put(round(lat, 6)); a.put(round(lon, 6));
            a.put(Double.isNaN(alt) ? JSONObject.NULL : round(alt, 1));
            a.put(t); a.put(round(acc, 1));
            o.put("p", a);
            line(o);
        } catch (Exception ignored) { }
    }

    private void altitude(double alt) {
        if (Double.isNaN(alt)) return;
        if (Double.isNaN(maxAlt) || alt > maxAlt) maxAlt = alt;
        if (Double.isNaN(minAlt) || alt < minAlt) minAlt = alt;
        double thr = baroUsed ? 3 : 8;                 // ignore small wobble
        if (Double.isNaN(refAlt)) { refAlt = alt; return; }
        double diff = alt - refAlt;
        if (diff >= thr) { climb += diff; refAlt = alt; }
        else if (diff <= -thr) { descent += -diff; refAlt = alt; }
    }

    public synchronized JSONObject addWaypoint(String name, String kind, String note) {
        if (Double.isNaN(lastLat)) return null;
        try {
            JSONObject w = new JSONObject();
            w.put("name", name == null || name.trim().isEmpty() ? "Waypoint " + (wps.size() + 1) : name.trim());
            w.put("kind", kind == null ? "other" : kind);
            w.put("note", note == null ? "" : note);
            w.put("lat", round(lastLat, 6));
            w.put("lon", round(lastLon, 6));
            w.put("alt", Double.isNaN(curAlt) ? JSONObject.NULL : round(curAlt, 1));
            w.put("time", System.currentTimeMillis());
            w.put("km", round(dist / 1000.0, 2));
            wps.add(w);
            JSONObject o = new JSONObject();
            o.put("w", w);
            line(o);
            return w;
        } catch (Exception e) { return null; }
    }

    /** Finishes the trek and returns it as a saved trek, or null if it was too short. */
    public synchronized JSONObject finish(String name) {
        if (state == PAUSED) resume();
        long end = System.currentTimeMillis();
        JSONObject t = null;
        if (pts.size() >= 2) {
            try {
                t = new JSONObject();
                t.put("id", "t" + startTime);
                t.put("name", name == null || name.trim().isEmpty() ? "Trek" : name.trim());
                t.put("start", startTime);
                t.put("end", end);
                t.put("moving", movingMs());
                t.put("dist", round(dist, 1));
                t.put("climb", round(climb, 1));
                t.put("descent", round(descent, 1));
                t.put("maxAlt", Double.isNaN(maxAlt) ? JSONObject.NULL : round(maxAlt, 1));
                t.put("minAlt", Double.isNaN(minAlt) ? JSONObject.NULL : round(minAlt, 1));
                t.put("steps", steps);
                JSONArray p = new JSONArray();
                for (double[] q : pts) {
                    JSONArray a = new JSONArray();
                    a.put(round(q[0], 6)); a.put(round(q[1], 6));
                    a.put(Double.isNaN(q[2]) ? JSONObject.NULL : round(q[2], 1));
                    a.put((long) q[3]);
                    p.put(a);
                }
                t.put("points", p);
                JSONArray w = new JSONArray();
                for (JSONObject o : wps) w.put(o);
                t.put("wps", w);
            } catch (Exception e) { t = null; }
        }
        discard();
        return t;
    }

    public synchronized void discard() {
        closeOut();
        //noinspection ResultOfMethodCallIgnored
        activeFile.delete();
        reset();
    }

    private void reset() {
        closeOut();
        state = IDLE;
        startTime = 0; pausedTotal = 0; pauseStart = 0;
        pts.clear(); wps.clear();
        dist = 0; climb = 0; descent = 0;
        maxAlt = Double.NaN; minAlt = Double.NaN; curAlt = Double.NaN; refAlt = Double.NaN;
        steps = -1; speed = 0;
    }

    /** Rebuilds an unfinished trek from active.jsonl after the app was killed. It continues PAUSED. */
    public synchronized boolean recover() {
        if (!activeFile.exists()) return false;
        List<String> lines = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(new FileReader(activeFile))) {
            String s;
            while ((s = r.readLine()) != null) if (!s.trim().isEmpty()) lines.add(s);
        } catch (Exception e) { return false; }
        if (lines.isEmpty()) return false;
        reset();
        try {
            JSONObject h = new JSONObject(lines.get(0));
            startTime = h.optLong("start", System.currentTimeMillis());
            intervalSec = h.optInt("interval", 5);
            baroUsed = h.optBoolean("baro", false);
        } catch (Exception e) { return false; }
        state = RECORDING;
        long lastT = startTime, pStart = 0;
        for (int i = 1; i < lines.size(); i++) {
            try {
                JSONObject o = new JSONObject(lines.get(i));
                if (o.has("p")) {
                    JSONArray a = o.getJSONArray("p");
                    double lat = a.getDouble(0), lon = a.getDouble(1);
                    double alt = a.isNull(2) ? Double.NaN : a.getDouble(2);
                    long t = a.getLong(3);
                    double acc = a.optDouble(4, 10);
                    double[] prev = pts.isEmpty() ? null : pts.get(pts.size() - 1);
                    if (prev != null) {
                        double d = haversine(prev[0], prev[1], lat, lon);
                        if (d < 2000) dist += d;
                    }
                    altitude(alt);
                    if (!Double.isNaN(alt)) curAlt = alt;
                    pts.add(new double[]{lat, lon, alt, t, acc});
                    lastLat = lat; lastLon = lon; lastT = t;
                } else if (o.has("w")) {
                    wps.add(o.getJSONObject("w"));
                } else if (o.has("pause")) {
                    pStart = o.getLong("pause");
                } else if (o.has("resume") && pStart > 0) {
                    pausedTotal += o.getLong("resume") - pStart;
                    pStart = 0;
                }
            } catch (Exception ignored) { }
        }
        // The time the app was dead counts as a pause.
        long gapFrom = pStart > 0 ? pStart : lastT;
        state = PAUSED;
        pauseStart = Math.max(gapFrom, startTime);
        try { out = new FileWriter(activeFile, true); } catch (Exception ignored) { }
        event("pause", pauseStart);          // a later resume adds the gap as paused time
        return true;
    }

    // ---------- live data for the screen ----------

    public synchronized JSONObject live() {
        JSONObject o = new JSONObject();
        try {
            o.put("state", state == RECORDING ? "rec" : state == PAUSED ? "paused" : "idle");
            o.put("start", startTime);
            o.put("moving", movingMs());
            o.put("dist", dist);
            o.put("climb", climb);
            o.put("descent", descent);
            o.put("alt", Double.isNaN(curAlt) ? JSONObject.NULL : curAlt);
            o.put("maxAlt", Double.isNaN(maxAlt) ? JSONObject.NULL : maxAlt);
            o.put("steps", steps);
            o.put("n", pts.size());
            o.put("wpn", wps.size());
            o.put("interval", intervalSec);
            o.put("lat", Double.isNaN(lastLat) ? JSONObject.NULL : lastLat);
            o.put("lon", Double.isNaN(lastLon) ? JSONObject.NULL : lastLon);
            o.put("acc", Double.isNaN(lastAcc) ? JSONObject.NULL : lastAcc);
            o.put("speed", speed);
            o.put("fixAge", lastFixTime == 0 ? -1 : System.currentTimeMillis() - lastFixTime);
        } catch (Exception ignored) { }
        return o;
    }

    public synchronized JSONArray pointsFrom(int from) {
        JSONArray a = new JSONArray();
        for (int i = Math.max(0, from); i < pts.size(); i++) {
            double[] q = pts.get(i);
            JSONArray p = new JSONArray();
            try {
                p.put(q[0]); p.put(q[1]);
                p.put(Double.isNaN(q[2]) ? JSONObject.NULL : q[2]);
                p.put((long) q[3]);
            } catch (Exception ignored) { }
            a.put(p);
        }
        return a;
    }

    public synchronized JSONArray waypoints() {
        JSONArray a = new JSONArray();
        for (JSONObject o : wps) a.put(o);
        return a;
    }

    // ---------- helpers ----------

    private void event(String k, long t) {
        try { JSONObject o = new JSONObject(); o.put(k, t); line(o); } catch (Exception ignored) { }
    }

    private void line(JSONObject o) {
        if (out == null) return;
        try { out.write(o.toString()); out.write('\n'); out.flush(); } catch (Exception ignored) { }
    }

    private void closeOut() {
        if (out != null) { try { out.close(); } catch (Exception ignored) { } out = null; }
    }

    static double round(double v, int d) {
        double m = Math.pow(10, d);
        return Math.round(v * m) / m;
    }

    public static double haversine(double la1, double lo1, double la2, double lo2) {
        double R = 6371000, p1 = Math.toRadians(la1), p2 = Math.toRadians(la2);
        double dp = p2 - p1, dl = Math.toRadians(lo2 - lo1);
        double a = Math.sin(dp / 2) * Math.sin(dp / 2) + Math.cos(p1) * Math.cos(p2) * Math.sin(dl / 2) * Math.sin(dl / 2);
        return 2 * R * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
    }
}
