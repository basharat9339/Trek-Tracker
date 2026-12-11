package com.basharat.trektracker

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.DashPathEffect
import android.location.Location
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Menu
import android.view.MenuItem
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.floatingactionbutton.FloatingActionButton
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import org.osmdroid.views.overlay.ScaleBarOverlay
import org.osmdroid.views.overlay.mylocation.GpsMyLocationProvider
import org.osmdroid.views.overlay.mylocation.MyLocationNewOverlay
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private lateinit var map: MapView
    private lateinit var myLoc: MyLocationNewOverlay
    private lateinit var trackLine: Polyline
    private lateinit var homeLine: Polyline
    private var startMarker: Marker? = null
    private val wpMarkers = ArrayList<Marker>()
    private var showHome = false

    private lateinit var tvDistance: TextView
    private lateinit var tvTime: TextView
    private lateinit var tvClimb: TextView
    private lateinit var tvAltitude: TextView
    private lateinit var tvSpeed: TextView
    private lateinit var tvBack: TextView
    private lateinit var tvGps: TextView
    private lateinit var btnStartStop: Button

    private val handler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            updateStats()
            handler.postDelayed(this, 1000)
        }
    }
    private val recorderListener: () -> Unit = { refresh() }

    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        if (hasLocationPerm()) onLocationGranted()
        else toast("Location permission is needed to record treks")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MapSetup.init(this)
        setContentView(R.layout.activity_main)
        title = "Trek Tracker"

        map = findViewById(R.id.map)
        MapSetup.apply(this, map)
        map.controller.setZoom(14.0)
        map.controller.setCenter(GeoPoint(35.85, 71.79)) // Chitral, until GPS has a fix

        homeLine = Polyline(map).apply {
            outlinePaint.color = ContextCompat.getColor(this@MainActivity, R.color.blue)
            outlinePaint.strokeWidth = 6f
            outlinePaint.pathEffect = DashPathEffect(floatArrayOf(24f, 16f), 0f)
            isEnabled = false
        }
        trackLine = Polyline(map).apply {
            outlinePaint.color = Color.rgb(211, 47, 47)
            outlinePaint.strokeWidth = 10f
        }
        map.overlays.add(homeLine)
        map.overlays.add(trackLine)
        map.overlays.add(ScaleBarOverlay(map))
        myLoc = MyLocationNewOverlay(GpsMyLocationProvider(this), map)
        map.overlays.add(myLoc)

        tvDistance = findViewById(R.id.tvDistance)
        tvTime = findViewById(R.id.tvTime)
        tvClimb = findViewById(R.id.tvClimb)
        tvAltitude = findViewById(R.id.tvAltitude)
        tvSpeed = findViewById(R.id.tvSpeed)
        tvBack = findViewById(R.id.tvBack)
        tvGps = findViewById(R.id.tvGps)
        btnStartStop = findViewById(R.id.btnStartStop)

        btnStartStop.setOnClickListener { onStartStop() }
        findViewById<Button>(R.id.btnWaypoint).setOnClickListener { onAddWaypoint() }
        findViewById<Button>(R.id.btnHome).setOnClickListener { onBackToStart() }
        findViewById<FloatingActionButton>(R.id.btnLocate).setOnClickListener {
            myLoc.myLocation?.let { map.controller.animateTo(it); myLoc.enableFollowLocation() }
                ?: toast("Waiting for GPS fix…")
        }

        if (hasLocationPerm()) onLocationGranted() else requestPerms()
        checkRecovery()
    }

    // ---------- permissions ----------
    private fun hasLocationPerm() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED

    private fun requestPerms() {
        val list = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        if (Build.VERSION.SDK_INT >= 33) list.add(Manifest.permission.POST_NOTIFICATIONS)
        permLauncher.launch(list.toTypedArray())
    }

    private fun onLocationGranted() {
        myLoc.enableMyLocation()
        myLoc.runOnFirstFix {
            runOnUiThread {
                if (!TrackRecorder.isRecording) myLoc.myLocation?.let {
                    map.controller.setZoom(16.0)
                    map.controller.animateTo(it)
                }
            }
        }
    }

    // ---------- actions ----------
    private fun onStartStop() {
        if (TrackRecorder.isRecording) {
            AlertDialog.Builder(this)
                .setTitle("Finish trek?")
                .setMessage("Stop recording and save this trek?")
                .setPositiveButton("Stop & save") { _, _ -> stopTrek() }
                .setNegativeButton("Keep going", null)
                .show()
            return
        }
        if (!hasLocationPerm()) { requestPerms(); return }
        TrackRecorder.start()
        TrekStore.clearProgress(this)
        ContextCompat.startForegroundService(this, Intent(this, TrackingService::class.java))
        showHome = false
        myLoc.enableFollowLocation()
        toast("Recording started")
        refresh()
    }

    private fun stopTrek() {
        stopService(Intent(this, TrackingService::class.java))
        val t = TrackRecorder.stop()
        TrekStore.clearProgress(this)
        if (t.points.isEmpty() && t.waypoints.isEmpty()) {
            toast("No GPS points were recorded, nothing saved")
            return
        }
        TrekStore.save(this, t)
        toast("Trek saved")
        startActivity(Intent(this, TrekDetailActivity::class.java).putExtra("id", t.id))
    }

    private fun currentLocation(): Location? = TrackRecorder.lastLocation ?: myLoc.lastFix

    private fun onAddWaypoint() {
        if (!TrackRecorder.isRecording) { toast("Start a trek first"); return }
        val loc = currentLocation() ?: run { toast("Waiting for GPS fix…"); return }
        val input = EditText(this).apply {
            setText("Waypoint ${TrackRecorder.waypoints.size + 1}")
            selectAll()
        }
        AlertDialog.Builder(this)
            .setTitle("Add waypoint")
            .setMessage("Name this spot (camp, spring, pass, bridge…)")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                val name = input.text.toString().trim().ifEmpty { "Waypoint" }
                TrackRecorder.addWaypoint(this, name, loc)
                toast("Waypoint “$name” saved")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun onBackToStart() {
        val start = TrackRecorder.points.firstOrNull() ?: run { toast("No start point yet"); return }
        val cur = currentLocation()
        showHome = !showHome
        if (showHome && cur != null) {
            myLoc.disableFollowLocation()
            val d = TrekMath.dist(cur.latitude, cur.longitude, start.lat, start.lon)
            if (d > 40) {
                val box = BoundingBox.fromGeoPoints(
                    listOf(GeoPoint(start.lat, start.lon), GeoPoint(cur.latitude, cur.longitude))
                )
                map.zoomToBoundingBox(box.increaseByScale(1.4f), true)
            } else {
                map.controller.animateTo(GeoPoint(start.lat, start.lon))
            }
            val b = TrekMath.bearing(cur.latitude, cur.longitude, start.lat, start.lon)
            toast("Start is ${TrekMath.fmtDist(d)} to the ${TrekMath.compass(b)} (${b.roundToInt()}°)")
        } else if (showHome) {
            map.controller.animateTo(GeoPoint(start.lat, start.lon))
        }
        refresh()
    }

    // ---------- UI ----------
    private fun refresh() {
        val pts = TrackRecorder.points
        trackLine.setPoints(pts.map { GeoPoint(it.lat, it.lon, it.ele) })

        val first = pts.firstOrNull()
        if (first != null) {
            val m = startMarker ?: Marker(map).also {
                it.title = "Start"
                it.icon = MapSetup.pin(this, Color.rgb(46, 125, 50))
                it.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                map.overlays.add(it)
                startMarker = it
            }
            m.position = GeoPoint(first.lat, first.lon)
        } else {
            startMarker?.let { map.overlays.remove(it) }
            startMarker = null
        }

        if (wpMarkers.size != TrackRecorder.waypoints.size) {
            wpMarkers.forEach { map.overlays.remove(it) }
            wpMarkers.clear()
            for (w in TrackRecorder.waypoints) {
                val m = Marker(map)
                m.position = GeoPoint(w.lat, w.lon)
                m.title = w.name
                m.icon = MapSetup.pin(this, ContextCompat.getColor(this, R.color.orange))
                m.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                map.overlays.add(m)
                wpMarkers.add(m)
            }
        }

        val cur = currentLocation()
        if (showHome && first != null && cur != null) {
            homeLine.setPoints(listOf(GeoPoint(cur.latitude, cur.longitude), GeoPoint(first.lat, first.lon)))
            homeLine.isEnabled = true
        } else {
            homeLine.isEnabled = false
        }

        if (TrackRecorder.isRecording) {
            btnStartStop.text = "Stop"
            btnStartStop.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.red))
        } else {
            btnStartStop.text = "Start"
            btnStartStop.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.green))
        }
        updateStats()
        map.invalidate()
    }

    private fun updateStats() {
        val rec = TrackRecorder.isRecording
        val hasTrek = TrackRecorder.points.isNotEmpty()
        tvDistance.text = if (rec || hasTrek) TrekMath.fmtDist(TrackRecorder.distance) else "–"
        tvTime.text = if (rec) TrekMath.fmtDur(System.currentTimeMillis() - TrackRecorder.startTime) else "–"
        tvClimb.text = if (rec || hasTrek)
            "${TrackRecorder.ascent.roundToInt()} / ${TrackRecorder.descent.roundToInt()} m" else "–"

        val loc = currentLocation()
        tvAltitude.text = if (loc != null && loc.hasAltitude()) "${loc.altitude.roundToInt()} m" else "–"
        tvSpeed.text = if (loc != null && loc.hasSpeed())
            String.format(java.util.Locale.US, "%.1f km/h", loc.speed * 3.6f) else "–"

        val start = TrackRecorder.points.firstOrNull()
        tvBack.text = if (start != null && loc != null) {
            val d = TrekMath.dist(loc.latitude, loc.longitude, start.lat, start.lon)
            val b = TrekMath.bearing(loc.latitude, loc.longitude, start.lat, start.lon)
            "${TrekMath.fmtDist(d)} ${TrekMath.compass(b)}"
        } else "–"

        tvGps.text = when {
            loc == null -> "GPS: waiting for fix…"
            loc.hasAccuracy() -> "GPS: ±${loc.accuracy.roundToInt()} m" +
                    (if (rec) "  ·  ${TrackRecorder.points.size} points · ${TrackRecorder.waypoints.size} waypoints" else "")
            else -> "GPS: fix"
        }
    }

    // ---------- recovery ----------
    private fun checkRecovery() {
        if (TrackRecorder.isRecording) return
        val t = TrekStore.loadProgress(this) ?: return
        if (t.points.isEmpty()) { TrekStore.clearProgress(this); return }
        AlertDialog.Builder(this)
            .setTitle("Unfinished trek found")
            .setMessage(
                "A trek from ${TrekMath.fmtDate(t.startTime)} was not saved " +
                        "(${TrekMath.fmtDist(t.distance)}, ${t.points.size} points). Save it?"
            )
            .setPositiveButton("Save") { _, _ ->
                t.name = "Recovered – " + TrekMath.fmtDate(t.startTime)
                TrekStore.save(this, t)
                TrekStore.clearProgress(this)
                toast("Trek recovered")
            }
            .setNegativeButton("Discard") { _, _ -> TrekStore.clearProgress(this) }
            .setCancelable(false)
            .show()
    }

    // ---------- menu ----------
    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.main, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_history -> startActivity(Intent(this, HistoryActivity::class.java))
            R.id.action_layer -> {
                val topo = MapSetup.toggle(this)
                MapSetup.apply(this, map)
                toast(if (topo) "Topographic map" else "Street map")
            }
            R.id.action_about -> showAbout()
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    private fun showAbout() {
        AlertDialog.Builder(this)
            .setTitle("Trek Tracker ${BuildConfig.VERSION_NAME}")
            .setMessage(
                "Offline trekking & route tracker.\n\n" +
                        "• Records your route with GPS, even with the screen off\n" +
                        "• Waypoints for camps, springs and passes\n" +
                        "• Back-to-start distance and direction\n" +
                        "• Trek history, elevation profile, GPX export\n\n" +
                        "GPS works without internet. Map tiles you have viewed once are saved " +
                        "on the phone and shown offline.\n\n" +
                        "Developed by Basharat Ahmad Hassan\nChitral, Pakistan\n\n" +
                        "Map data © OpenStreetMap contributors, OpenTopoMap"
            )
            .setPositiveButton("OK", null)
            .show()
    }

    // ---------- lifecycle ----------
    override fun onResume() {
        super.onResume()
        map.onResume()
        TrackRecorder.addListener(recorderListener)
        handler.post(ticker)
        refresh()
    }

    override fun onPause() {
        super.onPause()
        map.onPause()
        TrackRecorder.removeListener(recorderListener)
        handler.removeCallbacks(ticker)
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
