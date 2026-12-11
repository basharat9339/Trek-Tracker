package com.basharat.trektracker

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import org.osmdroid.views.overlay.ScaleBarOverlay
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

class TrekDetailActivity : AppCompatActivity() {

    private lateinit var map: MapView
    private lateinit var trek: Trek

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MapSetup.init(this)
        val id = intent.getStringExtra("id")
        val t = if (id != null) TrekStore.load(this, id) else null
        if (t == null) {
            Toast.makeText(this, "Trek not found", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        trek = t
        setContentView(R.layout.activity_detail)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        title = trek.name

        map = findViewById(R.id.map)
        MapSetup.apply(this, map)
        drawMap()
        findViewById<TextView>(R.id.tvStats).text = statsText()
        findViewById<ElevationProfileView>(R.id.profile).setTrek(trek)
    }

    private fun drawMap() {
        val geo = trek.points.map { GeoPoint(it.lat, it.lon, it.ele) }
        val line = Polyline(map).apply {
            outlinePaint.color = Color.rgb(211, 47, 47)
            outlinePaint.strokeWidth = 9f
            setPoints(geo)
        }
        map.overlays.add(line)
        map.overlays.add(ScaleBarOverlay(map))

        fun addPin(p: GeoPoint, title: String, color: Int, snippet: String? = null) {
            val m = Marker(map)
            m.position = p
            m.title = title
            if (snippet != null) m.snippet = snippet
            m.icon = MapSetup.pin(this, color)
            m.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
            map.overlays.add(m)
        }
        if (geo.isNotEmpty()) {
            addPin(geo.first(), "Start", Color.rgb(46, 125, 50))
            if (geo.size > 1) addPin(geo.last(), "Finish", Color.rgb(198, 40, 40))
        }
        val orange = ContextCompat.getColor(this, R.color.orange)
        for (w in trek.waypoints) {
            addPin(GeoPoint(w.lat, w.lon), w.name, orange, "${w.ele.roundToInt()} m")
        }

        val all = geo + trek.waypoints.map { GeoPoint(it.lat, it.lon) }
        if (all.isEmpty()) return
        map.controller.setZoom(16.0)
        map.controller.setCenter(all.first())
        if (all.size > 1) {
            val box = BoundingBox.fromGeoPoints(all)
            if (box.latitudeSpan > 0.0003 || box.longitudeSpan > 0.0003) {
                map.addOnFirstLayoutListener { _, _, _, _, _ ->
                    map.zoomToBoundingBox(box.increaseByScale(1.25f), false)
                }
            }
        }
    }

    private fun statsText(): String {
        val t = trek
        val (up, down) = t.climb
        val eles = t.points.map { it.ele }
        val hours = t.duration / 3_600_000.0
        val avg = if (hours > 0) t.distance / 1000.0 / hours else 0.0
        val sb = StringBuilder()
        sb.append("📅 ").append(TrekMath.fmtDate(t.startTime)).append('\n')
        sb.append("📏 ").append(TrekMath.fmtDist(t.distance))
            .append("   ⏱ ").append(TrekMath.fmtDur(t.duration))
            .append("   ").append(String.format(Locale.US, "%.1f km/h avg", avg)).append('\n')
        sb.append("⛰ ↑ ").append(up.roundToInt()).append(" m   ↓ ").append(down.roundToInt()).append(" m")
        if (eles.isNotEmpty()) {
            sb.append("   max ").append(eles.max().roundToInt()).append(" m")
                .append("   min ").append(eles.min().roundToInt()).append(" m")
        }
        sb.append('\n')
        sb.append("📍 ").append(t.points.size).append(" track points, ")
            .append(t.waypoints.size).append(" waypoints")
        if (t.waypoints.isNotEmpty()) {
            sb.append('\n')
            for (w in t.waypoints) sb.append("   • ").append(w.name).append(" (").append(w.ele.roundToInt()).append(" m)\n")
        }
        return sb.toString().trimEnd()
    }

    private fun shareGpx() {
        try {
            val dir = File(cacheDir, "gpx").apply { mkdirs() }
            val safe = trek.name.replace(Regex("[^A-Za-z0-9 _-]"), "").trim().ifEmpty { "trek" }
            val f = File(dir, "$safe.gpx")
            f.writeText(Gpx.build(trek))
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", f)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "application/gpx+xml"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, trek.name)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(send, "Share GPX"))
        } catch (e: Exception) {
            Toast.makeText(this, "Could not export: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun rename() {
        val input = EditText(this).apply { setText(trek.name); selectAll() }
        AlertDialog.Builder(this)
            .setTitle("Rename trek")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                val n = input.text.toString().trim()
                if (n.isNotEmpty()) {
                    trek.name = n
                    TrekStore.save(this, trek)
                    title = n
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun delete() {
        AlertDialog.Builder(this)
            .setTitle("Delete trek?")
            .setMessage("“${trek.name}” will be deleted permanently.")
            .setPositiveButton("Delete") { _, _ ->
                TrekStore.delete(this, trek.id)
                finish()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.detail, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_share -> shareGpx()
            R.id.action_rename -> rename()
            R.id.action_delete -> delete()
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    override fun onResume() {
        super.onResume()
        if (::map.isInitialized) map.onResume()
    }

    override fun onPause() {
        super.onPause()
        if (::map.isInitialized) map.onPause()
    }
}
