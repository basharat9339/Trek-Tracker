package com.basharat.trektracker

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

data class TrackPoint(val lat: Double, val lon: Double, val ele: Double, val time: Long)

data class Waypoint(val name: String, val lat: Double, val lon: Double, val ele: Double, val time: Long)

data class Trek(
    val id: String,
    var name: String,
    val startTime: Long,
    val endTime: Long,
    val points: List<TrackPoint>,
    val waypoints: List<Waypoint>
) {
    val distance: Double by lazy { TrekMath.totalDistance(points) }
    val climb: Pair<Double, Double> by lazy { TrekMath.climb(points) }
    val duration: Long get() = (endTime - startTime).coerceAtLeast(0L)
}

object TrekMath {
    private const val R = 6371000.0
    private const val CLIMB_THRESHOLD = 4.0

    fun dist(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val s = sin(dLat / 2).pow(2) +
                cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).pow(2)
        return 2 * R * asin(min(1.0, sqrt(s)))
    }

    fun bearing(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val p1 = Math.toRadians(lat1)
        val p2 = Math.toRadians(lat2)
        val dl = Math.toRadians(lon2 - lon1)
        val y = sin(dl) * cos(p2)
        val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
        return (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
    }

    fun compass(b: Double): String =
        arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")[(((b + 22.5) / 45.0).toInt()) % 8]

    fun totalDistance(p: List<TrackPoint>): Double {
        var d = 0.0
        for (i in 1 until p.size) d += dist(p[i - 1].lat, p[i - 1].lon, p[i].lat, p[i].lon)
        return d
    }

    /** Ascent / descent with a small dead-band so GPS altitude noise is not counted as climbing. */
    fun climb(p: List<TrackPoint>): Pair<Double, Double> {
        if (p.isEmpty()) return 0.0 to 0.0
        var up = 0.0
        var down = 0.0
        var ref = p[0].ele
        for (pt in p) {
            val d = pt.ele - ref
            if (d >= CLIMB_THRESHOLD) { up += d; ref = pt.ele }
            else if (d <= -CLIMB_THRESHOLD) { down -= d; ref = pt.ele }
        }
        return up to down
    }

    fun fmtDist(m: Double): String =
        if (m < 1000) "${m.roundToInt()} m" else String.format(Locale.US, "%.2f km", m / 1000.0)

    fun fmtDur(ms: Long): String {
        val s = ms / 1000
        return String.format(Locale.US, "%d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60)
    }

    fun fmtDate(t: Long): String = SimpleDateFormat("d MMM yyyy, HH:mm", Locale.getDefault()).format(Date(t))
}

object TrekStore {
    private fun dir(c: Context) = File(c.filesDir, "treks").apply { mkdirs() }
    private fun progressFile(c: Context) = File(c.filesDir, "inprogress.json")

    fun toJson(t: Trek): JSONObject {
        val pts = JSONArray()
        for (p in t.points) {
            pts.put(JSONArray().put(p.lat).put(p.lon).put(p.ele).put(p.time))
        }
        val wps = JSONArray()
        for (w in t.waypoints) {
            wps.put(
                JSONObject().put("name", w.name).put("lat", w.lat).put("lon", w.lon)
                    .put("ele", w.ele).put("time", w.time)
            )
        }
        return JSONObject()
            .put("id", t.id).put("name", t.name)
            .put("start", t.startTime).put("end", t.endTime)
            .put("points", pts).put("waypoints", wps)
    }

    fun fromJson(o: JSONObject): Trek {
        val pa = o.optJSONArray("points") ?: JSONArray()
        val pts = ArrayList<TrackPoint>(pa.length())
        for (i in 0 until pa.length()) {
            val a = pa.getJSONArray(i)
            pts.add(TrackPoint(a.getDouble(0), a.getDouble(1), a.getDouble(2), a.getLong(3)))
        }
        val wa = o.optJSONArray("waypoints") ?: JSONArray()
        val wps = ArrayList<Waypoint>(wa.length())
        for (i in 0 until wa.length()) {
            val w = wa.getJSONObject(i)
            wps.add(
                Waypoint(
                    w.optString("name", "Waypoint"), w.getDouble("lat"), w.getDouble("lon"),
                    w.optDouble("ele", 0.0), w.optLong("time", 0L)
                )
            )
        }
        return Trek(
            o.getString("id"), o.optString("name", "Trek"),
            o.optLong("start"), o.optLong("end"), pts, wps
        )
    }

    fun save(c: Context, t: Trek) {
        File(dir(c), "${t.id}.json").writeText(toJson(t).toString())
    }

    fun list(c: Context): List<Trek> =
        (dir(c).listFiles { f -> f.name.endsWith(".json") } ?: emptyArray())
            .mapNotNull { f -> runCatching { fromJson(JSONObject(f.readText())) }.getOrNull() }
            .sortedByDescending { it.startTime }

    fun load(c: Context, id: String): Trek? {
        val f = File(dir(c), "$id.json")
        if (!f.exists()) return null
        return runCatching { fromJson(JSONObject(f.readText())) }.getOrNull()
    }

    fun delete(c: Context, id: String) {
        File(dir(c), "$id.json").delete()
    }

    // ---- crash / battery-kill recovery of a trek in progress ----
    fun saveProgress(c: Context, t: Trek) {
        runCatching { progressFile(c).writeText(toJson(t).toString()) }
    }

    fun loadProgress(c: Context): Trek? {
        val f = progressFile(c)
        if (!f.exists()) return null
        return runCatching { fromJson(JSONObject(f.readText())) }.getOrNull()
    }

    fun clearProgress(c: Context) {
        progressFile(c).delete()
    }
}

object Gpx {
    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;")
        .replace(">", "&gt;").replace("\"", "&quot;")

    private fun iso(t: Long): String {
        val f = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        f.timeZone = java.util.TimeZone.getTimeZone("UTC")
        return f.format(Date(t))
    }

    private fun n(d: Double, digits: Int) = String.format(Locale.US, "%.${digits}f", d)

    fun build(t: Trek): String {
        val sb = StringBuilder()
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        sb.append("<gpx version=\"1.1\" creator=\"Trek Tracker by Basharat Ahmad Hassan\" ")
        sb.append("xmlns=\"http://www.topografix.com/GPX/1/1\">\n")
        sb.append("  <metadata><name>").append(esc(t.name)).append("</name><time>")
            .append(iso(t.startTime)).append("</time></metadata>\n")
        for (w in t.waypoints) {
            sb.append("  <wpt lat=\"").append(n(w.lat, 7)).append("\" lon=\"").append(n(w.lon, 7)).append("\">")
            sb.append("<ele>").append(n(w.ele, 1)).append("</ele>")
            sb.append("<time>").append(iso(w.time)).append("</time>")
            sb.append("<name>").append(esc(w.name)).append("</name></wpt>\n")
        }
        sb.append("  <trk><name>").append(esc(t.name)).append("</name><trkseg>\n")
        for (p in t.points) {
            sb.append("    <trkpt lat=\"").append(n(p.lat, 7)).append("\" lon=\"").append(n(p.lon, 7)).append("\">")
            sb.append("<ele>").append(n(p.ele, 1)).append("</ele>")
            sb.append("<time>").append(iso(p.time)).append("</time></trkpt>\n")
        }
        sb.append("  </trkseg></trk>\n</gpx>\n")
        return sb.toString()
    }
}
