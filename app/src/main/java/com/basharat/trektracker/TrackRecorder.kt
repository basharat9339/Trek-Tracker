package com.basharat.trektracker

import android.content.Context
import android.location.Location

/** Holds the trek being recorded. Shared by TrackingService (writer) and MainActivity (reader). */
object TrackRecorder {
    private const val MAX_ACCURACY_M = 35f
    private const val MIN_STEP_M = 5.0
    private const val CLIMB_THRESHOLD = 4.0

    val points = ArrayList<TrackPoint>()
    val waypoints = ArrayList<Waypoint>()

    var trekId = ""
        private set
    var startTime = 0L
        private set
    var isRecording = false
        private set
    var lastLocation: Location? = null
        private set
    var distance = 0.0
        private set
    var ascent = 0.0
        private set
    var descent = 0.0
        private set

    private var refAlt = Double.NaN
    private var sinceSave = 0
    private val listeners = LinkedHashSet<() -> Unit>()

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }
    private fun notifyListeners() { for (l in listeners.toList()) l() }

    fun start() {
        points.clear(); waypoints.clear()
        distance = 0.0; ascent = 0.0; descent = 0.0
        refAlt = Double.NaN; sinceSave = 0
        startTime = System.currentTimeMillis()
        trekId = "trek_$startTime"
        isRecording = true
        notifyListeners()
    }

    fun onLocation(ctx: Context, loc: Location) {
        lastLocation = loc
        if (isRecording && (!loc.hasAccuracy() || loc.accuracy <= MAX_ACCURACY_M)) {
            val last = points.lastOrNull()
            val ele = if (loc.hasAltitude()) loc.altitude else (last?.ele ?: 0.0)
            val step = if (last == null) 0.0 else TrekMath.dist(last.lat, last.lon, loc.latitude, loc.longitude)
            if (last == null || step >= MIN_STEP_M) {
                points.add(TrackPoint(loc.latitude, loc.longitude, ele, System.currentTimeMillis()))
                distance += step
                if (loc.hasAltitude()) updateClimb(ele)
                if (++sinceSave >= 15) {
                    sinceSave = 0
                    TrekStore.saveProgress(ctx, snapshot(defaultName()))
                }
            }
        }
        notifyListeners()
    }

    private fun updateClimb(alt: Double) {
        if (refAlt.isNaN()) { refAlt = alt; return }
        val d = alt - refAlt
        if (d >= CLIMB_THRESHOLD) { ascent += d; refAlt = alt }
        else if (d <= -CLIMB_THRESHOLD) { descent -= d; refAlt = alt }
    }

    fun addWaypoint(ctx: Context, name: String, loc: Location): Waypoint {
        val w = Waypoint(
            name, loc.latitude, loc.longitude,
            if (loc.hasAltitude()) loc.altitude else 0.0, System.currentTimeMillis()
        )
        waypoints.add(w)
        TrekStore.saveProgress(ctx, snapshot(defaultName()))
        notifyListeners()
        return w
    }

    fun defaultName() = "Trek " + TrekMath.fmtDate(startTime)

    fun snapshot(name: String) = Trek(
        trekId, name, startTime, System.currentTimeMillis(),
        ArrayList(points), ArrayList(waypoints)
    )

    fun stop(): Trek {
        val t = snapshot(defaultName())
        isRecording = false
        notifyListeners()
        return t
    }
}
