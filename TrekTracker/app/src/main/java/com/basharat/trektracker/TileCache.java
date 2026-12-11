package com.basharat.trektracker;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Map pictures (tiles). Every tile you look at is kept on the phone, so the same area
 * shows again with no internet. "Save area" fills the cache for a whole area in advance.
 */
public final class TileCache {

    public static final String UA = "TrekTracker/1.0 (Android; github.com/basharat9339)";

    private final File root;
    private volatile boolean cancel = false;
    private int rr = 0;

    public TileCache(Context c) {
        root = new File(c.getFilesDir(), "tiles");
    }

    public static boolean validLayer(String l) {
        return "topo".equals(l) || "sat".equals(l) || "road".equals(l);
    }

    private String url(String layer, int z, int x, int y) {
        switch (layer) {
            case "sat":
                return "https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/" + z + "/" + y + "/" + x;
            case "road":
                return "https://tile.openstreetmap.org/" + z + "/" + x + "/" + y + ".png";
            default:
                char s = "abc".charAt((rr++ & 0x7fffffff) % 3);
                return "https://" + s + ".tile.opentopomap.org/" + z + "/" + x + "/" + y + ".png";
        }
    }

    private File file(String layer, int z, int x, int y) {
        return new File(root, layer + "/" + z + "/" + x + "/" + y + ".img");
    }

    public static String mime(byte[] b) {
        return b.length > 3 && (b[0] & 0xff) == 0xFF && (b[1] & 0xff) == 0xD8 ? "image/jpeg" : "image/png";
    }

    /** Returns the tile's bytes from the phone, or downloads it when online. Null when not available. */
    public byte[] get(String layer, int z, int x, int y, boolean online) {
        File f = file(layer, z, x, y);
        if (f.exists() && f.length() > 0) {
            try { return readBytes(f); } catch (Exception ignored) { }
        }
        if (!online) return null;
        byte[] b = download(url(layer, z, x, y));
        if (b != null) save(f, b);
        return b;
    }

    private static byte[] readBytes(File f) throws Exception {
        try (InputStream in = new java.io.FileInputStream(f)) {
            byte[] b = new byte[(int) f.length()];
            int off = 0, n;
            while (off < b.length && (n = in.read(b, off, b.length - off)) > 0) off += n;
            return b;
        }
    }

    public boolean has(String layer, int z, int x, int y) {
        File f = file(layer, z, x, y);
        return f.exists() && f.length() > 0;
    }

    private static void save(File f, byte[] b) {
        try {
            //noinspection ResultOfMethodCallIgnored
            f.getParentFile().mkdirs();
            try (FileOutputStream o = new FileOutputStream(f)) { o.write(b); }
        } catch (Exception ignored) { }
    }

    private static byte[] download(String u) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(u).openConnection();
            c.setConnectTimeout(10000);
            c.setReadTimeout(15000);
            c.setRequestProperty("User-Agent", UA);
            if (c.getResponseCode() != 200) return null;
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
                byte[] b = bo.toByteArray();
                return b.length > 0 ? b : null;
            }
        } catch (Exception e) {
            return null;
        } finally { if (c != null) c.disconnect(); }
    }

    public interface Progress { void on(int done, int total, int failed, boolean finished); }

    /** tiles: flat array z,x,y,z,x,y... Runs on the caller's (background) thread. */
    public void downloadArea(String layer, int[] tiles, Progress p) {
        cancel = false;
        int total = tiles.length / 3, done = 0, failed = 0;
        for (int i = 0; i + 2 < tiles.length && !cancel; i += 3) {
            int z = tiles[i], x = tiles[i + 1], y = tiles[i + 2];
            if (!has(layer, z, x, y)) {
                byte[] b = download(url(layer, z, x, y));
                if (b != null) save(file(layer, z, x, y), b); else failed++;
                try { Thread.sleep(60); } catch (InterruptedException e) { break; }   // be gentle with the servers
            }
            done++;
            if (done % 10 == 0) p.on(done, total, failed, false);
        }
        p.on(done, total, failed, true);
    }

    public void cancel() { cancel = true; }

    public long sizeBytes() { return size(root); }

    private static long size(File f) {
        if (!f.exists()) return 0;
        if (f.isFile()) return f.length();
        long s = 0;
        File[] k = f.listFiles();
        if (k != null) for (File c : k) s += size(c);
        return s;
    }

    public void clear() { del(root); }

    private static void del(File f) {
        File[] k = f.listFiles();
        if (k != null) for (File c : k) del(c);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
