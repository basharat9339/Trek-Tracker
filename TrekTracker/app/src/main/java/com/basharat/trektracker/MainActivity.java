package com.basharat.trektracker;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.hardware.GeomagneticField;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.location.GnssStatus;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.location.OnNmeaMessageListener;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.MediaStore;
import android.provider.Settings;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Trek Tracker — offline trekking and route tracker.
 * Developed by Basharat Ahmad Hassan.
 *
 * The screens are in assets/index.html. This class reads the GPS, compass and barometer,
 * starts the recording service, stores treks and serves map tiles (kept on the phone for offline use).
 */
public class MainActivity extends Activity implements SensorEventListener, LocationListener {

    private static final int REQ_PERMS = 7;
    private static final String TILE_HOST = "tiles.trek.local";

    private WebView web;
    private LocationManager lm;
    private SensorManager sm;
    private Sensor sPressure, sRotation;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newCachedThreadPool();
    private final ExecutorService dl = Executors.newSingleThreadExecutor();

    private Recorder rec;
    private TrekStore store;
    private TileCache tiles;

    private float pressure = Float.NaN, heading = Float.NaN, declination = 0f;
    private long lastSensorPush = 0;
    private final float[] rotM = new float[9], orient = new float[3];
    private volatile double nmeaMsl = Double.NaN, nmeaSep = Double.NaN;
    private volatile long nmeaTime = 0;
    private volatile int satsUsed = -1, satsVisible = -1;
    private boolean listening = false;
    private Object gnssCb, nmeaCb;
    private int pendingStart = 0;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        rec = Recorder.get(this);
        store = new TrekStore(this);
        tiles = new TileCache(this);
        lm = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
        sm = (SensorManager) getSystemService(Context.SENSOR_SERVICE);
        if (sm != null) {
            sPressure = sm.getDefaultSensor(Sensor.TYPE_PRESSURE);
            sRotation = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR);
        }

        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(true);
        web.setBackgroundColor(0xFF0E1621);
        web.addJavascriptInterface(new Bridge(), "Android");
        web.setWebViewClient(new WebViewClient() {
            @Override public void onPageFinished(WebView v, String url) { sendStatus(); }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                if (u != null && TILE_HOST.equals(u.getHost())) return tile(u);
                return null;
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                if (u != null && ("http".equals(u.getScheme()) || "https".equals(u.getScheme()) || "mailto".equals(u.getScheme()))) {
                    try { startActivity(new Intent(Intent.ACTION_VIEW, u)); } catch (Exception ignored) { }
                    return true;
                }
                return false;
            }
        });
        setContentView(web);
        web.loadUrl("file:///android_asset/index.html");

        if (!hasLoc()) askPermissions();
    }

    /** https://tiles.trek.local/{layer}/{z}/{x}/{y} → a tile from the phone, or downloaded when online. */
    private WebResourceResponse tile(Uri u) {
        Map<String, String> h = new HashMap<>();
        h.put("Access-Control-Allow-Origin", "*");
        h.put("Cache-Control", "max-age=86400");
        try {
            List<String> p = u.getPathSegments();
            String layer = p.get(0);
            int z = Integer.parseInt(p.get(1)), x = Integer.parseInt(p.get(2)), y = Integer.parseInt(p.get(3));
            if (TileCache.validLayer(layer) && z >= 0 && z <= 19) {
                byte[] b = tiles.get(layer, z, x, y, isOnline());
                if (b != null) return new WebResourceResponse(TileCache.mime(b), null, 200, "OK", h, new ByteArrayInputStream(b));
            }
        } catch (Exception ignored) { }
        return new WebResourceResponse("image/png", null, 404, "Not found", h, new ByteArrayInputStream(new byte[0]));
    }

    // ---------- permissions ----------

    private boolean hasLoc() {
        return Build.VERSION.SDK_INT < 23
                || checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private void askPermissions() {
        if (Build.VERSION.SDK_INT < 23) return;
        List<String> p = new ArrayList<>();
        p.add(Manifest.permission.ACCESS_FINE_LOCATION);
        p.add(Manifest.permission.ACCESS_COARSE_LOCATION);
        if (Build.VERSION.SDK_INT >= 33) p.add(Manifest.permission.POST_NOTIFICATIONS);
        if (Build.VERSION.SDK_INT >= 29) p.add(Manifest.permission.ACTIVITY_RECOGNITION);
        requestPermissions(p.toArray(new String[0]), REQ_PERMS);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        super.onRequestPermissionsResult(code, perms, res);
        if (code != REQ_PERMS) return;
        stopListening();
        startListening();
        sendStatus();
        if (pendingStart > 0) {
            int iv = pendingStart;
            pendingStart = 0;
            if (hasLoc()) beginTrek(iv);
            else event("toast", "Location permission is needed to record a trek");
        }
    }

    private void beginTrek(int interval) {
        Intent i = new Intent(this, TrackService.class).setAction(TrackService.START)
                .putExtra(TrackService.EXTRA_INTERVAL, interval);
        startSvc(i);
        event("started", "");
    }

    private void startSvc(Intent i) {
        try {
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
            else startService(i);
        } catch (Exception e) {
            event("toast", "Could not start recording: " + e.getMessage());
        }
    }

    private void svc(String action) {
        Intent i = new Intent(this, TrackService.class).setAction(action);
        if (TrackService.STOP.equals(action)) {
            if (TrackService.running) startService(i);
        } else startSvc(i);
    }

    // ---------- lifecycle ----------

    @Override protected void onResume() { super.onResume(); web.onResume(); startListening(); sendStatus(); }
    @Override protected void onPause() { stopListening(); web.onPause(); super.onPause(); }
    @Override protected void onDestroy() { stopListening(); io.shutdownNow(); tiles.cancel(); dl.shutdownNow(); super.onDestroy(); }

    @Override
    public void onBackPressed() {
        web.evaluateJavascript("window.onBack?window.onBack():false", v -> {
            if (!"true".equals(v)) moveTaskToBack(true);
        });
    }

    // ---------- GPS, compass and barometer for the screens ----------

    private void startListening() {
        if (listening) return;
        listening = true;
        if (sm != null) {
            if (sPressure != null) sm.registerListener(this, sPressure, SensorManager.SENSOR_DELAY_NORMAL);
            if (sRotation != null) sm.registerListener(this, sRotation, SensorManager.SENSOR_DELAY_UI);
        }
        if (!hasLoc() || lm == null) return;
        try {
            if (lm.getAllProviders().contains(LocationManager.GPS_PROVIDER))
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000, 0, this, Looper.getMainLooper());
            if (lm.getAllProviders().contains(LocationManager.NETWORK_PROVIDER))
                lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 10000, 0, this, Looper.getMainLooper());
            Location last = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER);
            if (last == null && lm.getAllProviders().contains(LocationManager.NETWORK_PROVIDER))
                last = lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER);
            if (last != null) onLocationChanged(last);
            if (Build.VERSION.SDK_INT >= 24) {
                GnssStatus.Callback cb = new GnssStatus.Callback() {
                    @Override public void onSatelliteStatusChanged(GnssStatus st) {
                        int used = 0, n = st.getSatelliteCount();
                        for (int i = 0; i < n; i++) if (st.usedInFix(i)) used++;
                        satsUsed = used; satsVisible = n;
                    }
                    @Override public void onStopped() { satsUsed = 0; }
                };
                lm.registerGnssStatusCallback(cb, ui);
                gnssCb = cb;
                OnNmeaMessageListener nl = (msg, ts) -> {
                    double[] r = Alt.parseGga(msg);
                    if (r != null) { nmeaMsl = r[0]; nmeaSep = r[1]; nmeaTime = System.currentTimeMillis(); }
                };
                lm.addNmeaListener(nl, ui);
                nmeaCb = nl;
            }
        } catch (SecurityException ignored) { }
    }

    private void stopListening() {
        if (!listening) return;
        listening = false;
        if (sm != null) sm.unregisterListener(this);
        if (lm != null) {
            try {
                lm.removeUpdates(this);
                if (Build.VERSION.SDK_INT >= 24) {
                    if (gnssCb != null) lm.unregisterGnssStatusCallback((GnssStatus.Callback) gnssCb);
                    if (nmeaCb != null) lm.removeNmeaListener((OnNmeaMessageListener) nmeaCb);
                }
            } catch (Exception ignored) { }
        }
    }

    @Override
    public void onLocationChanged(Location loc) {
        final Location l = new Location(loc);
        io.execute(() -> {
            try {
                double msl = Alt.msl(MainActivity.this, l, nmeaMsl, nmeaSep, nmeaTime);
                JSONObject o = new JSONObject();
                o.put("lat", l.getLatitude());
                o.put("lon", l.getLongitude());
                o.put("acc", l.hasAccuracy() ? l.getAccuracy() : JSONObject.NULL);
                o.put("gps", LocationManager.GPS_PROVIDER.equals(l.getProvider()));
                o.put("alt", Double.isNaN(msl) ? JSONObject.NULL : msl);
                o.put("speed", l.hasSpeed() ? l.getSpeed() : JSONObject.NULL);
                o.put("time", l.getTime());
                o.put("sats", satsUsed);
                o.put("satsView", satsVisible);
                if (l.hasAltitude()) declination = new GeomagneticField((float) l.getLatitude(), (float) l.getLongitude(),
                        (float) l.getAltitude(), System.currentTimeMillis()).getDeclination();
                send("loc", o);
            } catch (Exception ignored) { }
        });
    }

    @Override public void onProviderEnabled(String p) { sendStatus(); }
    @Override public void onProviderDisabled(String p) { sendStatus(); }
    @Override public void onStatusChanged(String p, int s, Bundle b) { }

    @Override
    public void onSensorChanged(SensorEvent e) {
        int t = e.sensor.getType();
        if (t == Sensor.TYPE_PRESSURE) pressure = e.values[0];
        else if (t == Sensor.TYPE_ROTATION_VECTOR) {
            SensorManager.getRotationMatrixFromVector(rotM, e.values);
            SensorManager.getOrientation(rotM, orient);
            float az = (float) Math.toDegrees(orient[0]) + declination;
            heading = (az + 360f) % 360f;
        }
        long now = System.currentTimeMillis();
        if (now - lastSensorPush < 120) return;
        lastSensorPush = now;
        try {
            JSONObject o = new JSONObject();
            o.put("p", Float.isNaN(pressure) ? JSONObject.NULL : pressure);
            o.put("hdg", Float.isNaN(heading) ? JSONObject.NULL : heading);
            o.put("sats", satsUsed);
            o.put("satsView", satsVisible);
            send("sens", o);
        } catch (Exception ignored) { }
    }

    @Override public void onAccuracyChanged(Sensor s, int a) { }

    // ---------- talking to the screen ----------

    private void send(String type, JSONObject o) {
        try { o.put("type", type); } catch (Exception ignored) { }
        final String js = "window.onNative&&window.onNative(" + o.toString() + ")";
        ui.post(() -> web.evaluateJavascript(js, null));
    }

    private void event(String type, String msg) {
        try { JSONObject o = new JSONObject(); o.put("msg", msg); send(type, o); } catch (Exception ignored) { }
    }

    private void sendStatus() {
        try {
            JSONObject o = new JSONObject();
            o.put("perm", hasLoc());
            boolean gpsOn = false;
            try { gpsOn = lm != null && lm.isProviderEnabled(LocationManager.GPS_PROVIDER); } catch (Exception ignored) { }
            o.put("gpsOn", gpsOn);
            o.put("baro", sPressure != null);
            o.put("compass", sRotation != null);
            o.put("online", isOnline());
            o.put("unfinished", rec.hasUnfinished() && !TrackService.running);
            o.put("battery", batteryFree());
            o.put("maker", Build.MANUFACTURER);
            o.put("sdk", Build.VERSION.SDK_INT);
            send("status", o);
        } catch (Exception ignored) { }
    }

    private boolean isOnline() {
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            NetworkInfo ni = cm.getActiveNetworkInfo();
            return ni != null && ni.isConnected();
        } catch (Exception e) { return false; }
    }

    private boolean batteryFree() {
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        } catch (Exception e) { return true; }
    }

    private File writeShareFile(String id) throws Exception {
        JSONObject t = new JSONObject(store.get(id));
        File f = new File(GpxProvider.dir(this), TrekStore.fileName(t.optString("name", "trek")));
        try (OutputStream o = new FileOutputStream(f)) { o.write(store.gpx(id).getBytes(StandardCharsets.UTF_8)); }
        return f;
    }

    class Bridge {
        @JavascriptInterface public void status() { ui.post(MainActivity.this::sendStatus); }
        @JavascriptInterface public void requestPermission() { ui.post(MainActivity.this::askPermissions); }
        @JavascriptInterface public boolean online() { return isOnline(); }

        @JavascriptInterface public void openLocationSettings() {
            ui.post(() -> { try { startActivity(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)); } catch (Exception ignored) { } });
        }

        @JavascriptInterface public void batterySettings() {
            ui.post(() -> {
                try {
                    startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            Uri.parse("package:" + getPackageName())));
                } catch (Exception e) {
                    try { startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)); } catch (Exception ignored) { }
                }
            });
        }

        @JavascriptInterface public void appSettings() {
            ui.post(() -> {
                try {
                    startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())));
                } catch (Exception ignored) { }
            });
        }

        // --- recording ---

        @JavascriptInterface public void start(int interval) {
            final int iv = Math.max(1, Math.min(60, interval));
            ui.post(() -> {
                if (hasLoc()) beginTrek(iv);
                else { pendingStart = iv; askPermissions(); }
            });
        }

        @JavascriptInterface public void pause() { ui.post(() -> svc(TrackService.PAUSE)); }
        @JavascriptInterface public void resume() { ui.post(() -> svc(TrackService.RESUME)); }

        /** Continue an unfinished trek left by a crash. */
        @JavascriptInterface public boolean recover() {
            if (rec.state == Recorder.IDLE && !rec.recover()) return false;
            ui.post(() -> svc(TrackService.RECOVER));
            return true;
        }

        @JavascriptInterface public String stop(String name) {
            if (rec.state == Recorder.IDLE && rec.hasUnfinished()) rec.recover();
            JSONObject t = rec.finish(name);
            ui.post(() -> svc(TrackService.STOP));
            if (t == null) return "";
            try { store.save(t); return t.getString("id"); } catch (Exception e) { return ""; }
        }

        @JavascriptInterface public void discard() {
            rec.discard();
            ui.post(() -> svc(TrackService.STOP));
        }

        @JavascriptInterface public String live() {
            JSONObject o = rec.live();
            try { o.put("svc", TrackService.running); } catch (Exception ignored) { }
            return o.toString();
        }

        @JavascriptInterface public String points(int from) { return rec.pointsFrom(from).toString(); }
        @JavascriptInterface public String waypoints() { return rec.waypoints().toString(); }

        @JavascriptInterface public String addWaypoint(String name, String kind, String note) {
            JSONObject w = rec.addWaypoint(name, kind, note);
            return w == null ? "" : w.toString();
        }

        // --- saved treks ---

        @JavascriptInterface public String listTreks() { return store.list().toString(); }
        @JavascriptInterface public String getTrek(String id) { return store.get(id); }
        @JavascriptInterface public boolean deleteTrek(String id) { return store.delete(id); }
        @JavascriptInterface public boolean renameTrek(String id, String name) { return store.rename(id, name); }

        @JavascriptInterface public void shareGpx(final String id) {
            io.execute(() -> {
                try {
                    File f = writeShareFile(id);
                    Uri u = GpxProvider.uriFor(f.getName());
                    Intent i = new Intent(Intent.ACTION_SEND);
                    i.setType("application/gpx+xml");
                    i.putExtra(Intent.EXTRA_STREAM, u);
                    i.putExtra(Intent.EXTRA_SUBJECT, f.getName());
                    i.setClipData(ClipData.newRawUri(f.getName(), u));
                    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    ui.post(() -> startActivity(Intent.createChooser(i, "Share trek")));
                } catch (Exception e) { event("toast", "Could not share this trek"); }
            });
        }

        @JavascriptInterface public void saveGpx(final String id) {
            io.execute(() -> {
                try {
                    JSONObject t = new JSONObject(store.get(id));
                    String name = TrekStore.fileName(t.optString("name", "trek"));
                    byte[] data = store.gpx(id).getBytes(StandardCharsets.UTF_8);
                    if (Build.VERSION.SDK_INT >= 29) {
                        ContentValues v = new ContentValues();
                        v.put(MediaStore.Downloads.DISPLAY_NAME, name);
                        v.put(MediaStore.Downloads.MIME_TYPE, "application/gpx+xml");
                        v.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/TrekTracker");
                        Uri u = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                        if (u == null) throw new Exception("no uri");
                        try (OutputStream o = getContentResolver().openOutputStream(u)) {
                            if (o == null) throw new Exception("no stream");
                            o.write(data);
                        }
                        event("toast", "Saved to Downloads/TrekTracker/" + name);
                    } else {
                        File d = new File(getExternalFilesDir(null), "gpx");
                        //noinspection ResultOfMethodCallIgnored
                        d.mkdirs();
                        File f = new File(d, name);
                        try (OutputStream o = new FileOutputStream(f)) { o.write(data); }
                        event("toast", "Saved to " + f.getAbsolutePath());
                    }
                } catch (Exception e) { event("toast", "Could not save the GPX file"); }
            });
        }

        // --- offline maps ---

        /** tiles: "z,x,y;z,x,y;..." */
        @JavascriptInterface public void saveArea(final String layer, final String list) {
            if (!TileCache.validLayer(layer) || "road".equals(layer)) return;
            final String[] items = list.split(";");
            final int[] t = new int[items.length * 3];
            int n = 0;
            for (String it : items) {
                String[] q = it.split(",");
                if (q.length != 3) continue;
                try {
                    t[n] = Integer.parseInt(q[0]); t[n + 1] = Integer.parseInt(q[1]); t[n + 2] = Integer.parseInt(q[2]);
                    n += 3;
                } catch (NumberFormatException ignored) { }
            }
            final int[] tt = java.util.Arrays.copyOf(t, n);
            dl.execute(() -> tiles.downloadArea(layer, tt, (done, total, failed, fin) -> {
                try {
                    JSONObject o = new JSONObject();
                    o.put("done", done); o.put("total", total); o.put("failed", failed); o.put("finished", fin);
                    send("dl", o);
                } catch (Exception ignored) { }
            }));
        }

        @JavascriptInterface public void cancelArea() { tiles.cancel(); }
        @JavascriptInterface public double cacheMb() { return tiles.sizeBytes() / 1048576.0; }
        @JavascriptInterface public void clearCache() { io.execute(tiles::clear); }
    }
}
