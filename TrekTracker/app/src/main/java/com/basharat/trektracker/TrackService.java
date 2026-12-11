package com.basharat.trektracker;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.location.OnNmeaMessageListener;
import android.os.Build;
import android.os.Bundle;
import android.graphics.drawable.Icon;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

import java.util.Locale;

/**
 * Keeps recording the trek with the screen off or while you use other apps.
 * Android shows its notification the whole time; it stops when you press Stop.
 */
public class TrackService extends Service implements LocationListener, SensorEventListener {

    public static final String START = "start", PAUSE = "pause", RESUME = "resume", STOP = "stop", RECOVER = "recover";
    public static final String EXTRA_INTERVAL = "interval";
    private static final int NOTE_ID = 42;
    private static final String CHANNEL = "trek";

    public static volatile boolean running = false;

    private Recorder rec;
    private LocationManager lm;
    private SensorManager sm;
    private Sensor sPressure, sSteps;
    private PowerManager.WakeLock wake;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private boolean listening = false;
    private Object nmeaCb;
    private HandlerThread gpsThread;

    // altitude helpers
    private volatile double nmeaMsl = Double.NaN, nmeaSep = Double.NaN;
    private volatile long nmeaTime = 0;
    private volatile float pressure = Float.NaN;
    private double baroOffset = Double.NaN;
    private int offsetN = 0;
    private long stepBase = -1;

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!running) return;
            updateNote();
            ui.postDelayed(this, 5000);
        }
    };

    @Override public IBinder onBind(Intent i) { return null; }

    @Override
    public void onCreate() {
        super.onCreate();
        rec = Recorder.get(this);
        lm = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
        sm = (SensorManager) getSystemService(Context.SENSOR_SERVICE);
        if (sm != null) {
            sPressure = sm.getDefaultSensor(Sensor.TYPE_PRESSURE);
            sSteps = sm.getDefaultSensor(Sensor.TYPE_STEP_COUNTER);
        }
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Trek recording", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("Shows while a trek is being recorded");
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) nm.createNotificationChannel(ch);
        }
    }

    public static boolean hasBarometer(Context c) {
        SensorManager s = (SensorManager) c.getSystemService(Context.SENSOR_SERVICE);
        return s != null && s.getDefaultSensor(Sensor.TYPE_PRESSURE) != null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String a = intent == null ? null : intent.getAction();
        if (a == null) {
            // Android restarted us after killing the app: pick the trek up again from the saved file.
            if (rec.state == Recorder.IDLE && rec.recover()) rec.resume();
            if (rec.state == Recorder.IDLE) { stopSelf(); return START_NOT_STICKY; }
            a = "";
        }
        switch (a) {
            case START:
                rec.start(intent.getIntExtra(EXTRA_INTERVAL, 5), sPressure != null);
                resetAltitude();
                break;
            case PAUSE:
                rec.pause();
                break;
            case RESUME:
                rec.resume();
                break;
            case STOP:
                shutdown();
                return START_NOT_STICKY;
            default:
                break;
        }
        if (!goForeground()) { stopSelf(); return START_NOT_STICKY; }
        startListening();
        updateNote();
        return START_STICKY;
    }

    private void resetAltitude() {
        baroOffset = Double.NaN; offsetN = 0; stepBase = -1;
    }

    private boolean goForeground() {
        try {
            Notification n = buildNote();
            if (Build.VERSION.SDK_INT >= 29) startForeground(NOTE_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
            else startForeground(NOTE_ID, n);
            running = true;
            ui.removeCallbacks(tick);
            ui.postDelayed(tick, 5000);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void shutdown() {
        running = false;
        ui.removeCallbacks(tick);
        stopListening();
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE);
        else stopForeground(true);
        stopSelf();
    }

    @Override
    public void onDestroy() {
        running = false;
        ui.removeCallbacks(tick);
        stopListening();
        super.onDestroy();
    }

    // ---------- notification ----------

    private Notification buildNote() {
        Intent open = new Intent(this, MainActivity.class).setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int pf = Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT
                : PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, pf);
        boolean paused = rec.state == Recorder.PAUSED;
        Intent toggle = new Intent(this, TrackService.class).setAction(paused ? RESUME : PAUSE);
        PendingIntent tp = PendingIntent.getService(this, 1, toggle, pf);

        String title = paused ? "Trek paused" : "Recording trek";
        String text = String.format(Locale.US, "%.2f km  ·  %s  ·  ▲ %d m",
                rec.dist / 1000.0, clock(rec.movingMs()), Math.round(rec.climb));

        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
        b.setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(pi)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false);
        b.addAction(new Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_stat), paused ? "Resume" : "Pause", tp).build());
        if (Build.VERSION.SDK_INT >= 31) b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        return b.build();
    }

    private void updateNote() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null && running) nm.notify(NOTE_ID, buildNote());
        } catch (Exception ignored) { }
    }

    static String clock(long ms) {
        long s = ms / 1000;
        return String.format(Locale.US, "%d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60);
    }

    // ---------- GPS and sensors ----------

    private boolean hasLoc() {
        return Build.VERSION.SDK_INT < 23
                || checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private void startListening() {
        if (listening) return;
        listening = true;
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null) {
                wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TrekTracker:rec");
                wake.acquire(14L * 3600 * 1000);
            }
        } catch (Exception ignored) { }
        if (sm != null) {
            if (sPressure != null) sm.registerListener(this, sPressure, SensorManager.SENSOR_DELAY_NORMAL);
            boolean stepPerm = Build.VERSION.SDK_INT < 29
                    || checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED;
            if (sSteps != null && stepPerm) sm.registerListener(this, sSteps, SensorManager.SENSOR_DELAY_NORMAL);
        }
        if (!hasLoc() || lm == null) return;
        try {
            long ms = Math.max(1, rec.intervalSec) * 1000L;
            gpsThread = new HandlerThread("gps");
            gpsThread.start();
            Looper lp = gpsThread.getLooper();
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, ms, 0, this, lp);
            if (Build.VERSION.SDK_INT >= 24) {
                OnNmeaMessageListener nl = (msg, ts) -> parseNmea(msg);
                lm.addNmeaListener(nl, new Handler(lp));
                nmeaCb = nl;
            }
        } catch (Exception ignored) { }
    }

    private void stopListening() {
        if (!listening) return;
        listening = false;
        if (sm != null) sm.unregisterListener(this);
        if (lm != null) {
            try {
                lm.removeUpdates(this);
                if (Build.VERSION.SDK_INT >= 24 && nmeaCb != null) lm.removeNmeaListener((OnNmeaMessageListener) nmeaCb);
            } catch (Exception ignored) { }
        }
        if (gpsThread != null) { gpsThread.quitSafely(); gpsThread = null; }
        if (wake != null && wake.isHeld()) { try { wake.release(); } catch (Exception ignored) { } }
        wake = null;
    }

    private void parseNmea(String msg) {
        double[] r = Alt.parseGga(msg);
        if (r != null) { nmeaMsl = r[0]; nmeaSep = r[1]; nmeaTime = System.currentTimeMillis(); }
    }

    @Override
    public void onLocationChanged(Location l) {
        double msl = Alt.msl(this, l, nmeaMsl, nmeaSep, nmeaTime);
        double acc = l.hasAccuracy() ? l.getAccuracy() : 50;
        double best = msl;
        if (!Float.isNaN(pressure)) {
            double baro = SensorManager.getAltitude(SensorManager.PRESSURE_STANDARD_ATMOSPHERE, pressure);
            if (!Double.isNaN(msl) && acc <= 20) {
                double sample = msl - baro;
                if (offsetN == 0) baroOffset = sample;
                else baroOffset += (sample - baroOffset) * (offsetN < 10 ? 1.0 / (offsetN + 1) : 0.03);
                offsetN++;
            }
            if (offsetN >= 3) best = baro + baroOffset;
        }
        rec.addFix(l.getLatitude(), l.getLongitude(), best, acc, System.currentTimeMillis(),
                l.hasSpeed() ? l.getSpeed() : 0);
    }

    @Override public void onProviderEnabled(String p) { }
    @Override public void onProviderDisabled(String p) { }
    @Override public void onStatusChanged(String p, int s, Bundle b) { }

    @Override
    public void onSensorChanged(SensorEvent e) {
        int t = e.sensor.getType();
        if (t == Sensor.TYPE_PRESSURE) {
            float p = e.values[0];
            pressure = Float.isNaN(pressure) ? p : pressure + (p - pressure) * 0.2f;
        } else if (t == Sensor.TYPE_STEP_COUNTER) {
            long v = (long) e.values[0];
            if (stepBase < 0) stepBase = v - Math.max(0, rec.steps);
            if (rec.state == Recorder.RECORDING) rec.setSteps(v - stepBase);
            else stepBase = v - Math.max(0, rec.steps);   // don't count steps while paused
        }
    }

    @Override public void onAccuracyChanged(Sensor s, int a) { }
}
