package com.basharat.trektracker;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/** Saved treks: one JSON file per trek plus a small index, all inside the app's own storage. */
public final class TrekStore {

    private final File dir, index;

    public TrekStore(Context c) {
        dir = new File(c.getFilesDir(), "treks");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        index = new File(dir, "index.json");
    }

    public synchronized void save(JSONObject trek) throws Exception {
        String id = trek.getString("id");
        write(new File(dir, id + ".json"), trek.toString());
        JSONArray idx = list();
        JSONArray n = new JSONArray();
        n.put(summary(trek));
        for (int i = 0; i < idx.length(); i++) {
            JSONObject o = idx.getJSONObject(i);
            if (!id.equals(o.optString("id"))) n.put(o);
        }
        write(index, n.toString());
    }

    public synchronized JSONArray list() {
        try { return new JSONArray(read(index)); } catch (Exception e) { return new JSONArray(); }
    }

    public synchronized String get(String id) {
        try { return read(file(id)); } catch (Exception e) { return ""; }
    }

    public synchronized boolean delete(String id) {
        try {
            JSONArray idx = list(), n = new JSONArray();
            for (int i = 0; i < idx.length(); i++) {
                JSONObject o = idx.getJSONObject(i);
                if (!id.equals(o.optString("id"))) n.put(o);
            }
            write(index, n.toString());
            //noinspection ResultOfMethodCallIgnored
            file(id).delete();
            return true;
        } catch (Exception e) { return false; }
    }

    public synchronized boolean rename(String id, String name) {
        try {
            JSONObject t = new JSONObject(read(file(id)));
            t.put("name", name);
            save(t);
            return true;
        } catch (Exception e) { return false; }
    }

    private File file(String id) {
        if (!id.matches("[A-Za-z0-9_-]{1,40}")) throw new IllegalArgumentException("bad id");
        return new File(dir, id + ".json");
    }

    private static JSONObject summary(JSONObject t) throws Exception {
        JSONObject s = new JSONObject();
        String[] keys = {"id", "name", "start", "end", "moving", "dist", "climb", "descent", "maxAlt", "minAlt", "steps"};
        for (String k : keys) if (t.has(k)) s.put(k, t.get(k));
        // a light outline of the route for the list thumbnail
        JSONArray p = t.optJSONArray("points"), thumb = new JSONArray();
        if (p != null && p.length() > 0) {
            int step = Math.max(1, p.length() / 40);
            for (int i = 0; i < p.length(); i += step) {
                JSONArray q = p.getJSONArray(i), a = new JSONArray();
                a.put(q.getDouble(0)); a.put(q.getDouble(1));
                thumb.put(a);
            }
            JSONArray last = p.getJSONArray(p.length() - 1), a = new JSONArray();
            a.put(last.getDouble(0)); a.put(last.getDouble(1));
            thumb.put(a);
        }
        s.put("thumb", thumb);
        JSONArray w = t.optJSONArray("wps");
        s.put("wpn", w == null ? 0 : w.length());
        return s;
    }

    // ---------- GPX ----------

    public synchronized String gpx(String id) throws Exception {
        JSONObject t = new JSONObject(read(file(id)));
        SimpleDateFormat iso = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US);
        iso.setTimeZone(TimeZone.getTimeZone("UTC"));
        StringBuilder b = new StringBuilder();
        b.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        b.append("<gpx version=\"1.1\" creator=\"Trek Tracker by Basharat Ahmad Hassan\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n");
        b.append("  <metadata><name>").append(esc(t.optString("name"))).append("</name><time>")
                .append(iso.format(new Date(t.optLong("start")))).append("</time></metadata>\n");
        JSONArray w = t.optJSONArray("wps");
        if (w != null) for (int i = 0; i < w.length(); i++) {
            JSONObject o = w.getJSONObject(i);
            b.append("  <wpt lat=\"").append(o.optDouble("lat")).append("\" lon=\"").append(o.optDouble("lon")).append("\">");
            if (!o.isNull("alt")) b.append("<ele>").append(o.optDouble("alt")).append("</ele>");
            b.append("<time>").append(iso.format(new Date(o.optLong("time")))).append("</time>");
            b.append("<name>").append(esc(o.optString("name"))).append("</name>");
            String note = o.optString("note");
            if (!note.isEmpty()) b.append("<desc>").append(esc(note)).append("</desc>");
            b.append("<type>").append(esc(o.optString("kind"))).append("</type></wpt>\n");
        }
        b.append("  <trk><name>").append(esc(t.optString("name"))).append("</name><trkseg>\n");
        JSONArray p = t.getJSONArray("points");
        for (int i = 0; i < p.length(); i++) {
            JSONArray q = p.getJSONArray(i);
            b.append("    <trkpt lat=\"").append(q.getDouble(0)).append("\" lon=\"").append(q.getDouble(1)).append("\">");
            if (!q.isNull(2)) b.append("<ele>").append(q.getDouble(2)).append("</ele>");
            b.append("<time>").append(iso.format(new Date(q.getLong(3)))).append("</time></trkpt>\n");
        }
        b.append("  </trkseg></trk>\n</gpx>\n");
        return b.toString();
    }

    public static String fileName(String name) {
        String n = name.replaceAll("[^A-Za-z0-9 _-]", "").trim().replace(' ', '_');
        return (n.isEmpty() ? "trek" : n) + ".gpx";
    }

    private static String esc(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    // ---------- files ----------

    static String read(File f) throws Exception {
        try (InputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[(int) f.length()];
            int off = 0, n;
            while (off < buf.length && (n = in.read(buf, off, buf.length - off)) > 0) off += n;
            return new String(buf, 0, off, StandardCharsets.UTF_8);
        }
    }

    static void write(File f, String s) throws Exception {
        File tmp = new File(f.getPath() + ".tmp");
        try (OutputStream o = new FileOutputStream(tmp)) { o.write(s.getBytes(StandardCharsets.UTF_8)); }
        if (!tmp.renameTo(f)) {
            try (OutputStream o = new FileOutputStream(f)) { o.write(s.getBytes(StandardCharsets.UTF_8)); }
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        }
    }
}
