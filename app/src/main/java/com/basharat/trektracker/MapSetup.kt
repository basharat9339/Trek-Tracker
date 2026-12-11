package com.basharat.trektracker

import android.content.Context
import android.graphics.drawable.Drawable
import androidx.core.content.ContextCompat
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.views.MapView
import java.io.File

object MapSetup {
    private const val PREFS = "trek_prefs"

    /** Map tiles are cached inside the app, so areas you have viewed once stay available offline. */
    fun init(c: Context) {
        val cfg = Configuration.getInstance()
        cfg.load(c, c.getSharedPreferences("osmdroid", Context.MODE_PRIVATE))
        cfg.userAgentValue = c.packageName
        val base = File(c.filesDir, "osmdroid")
        cfg.osmdroidBasePath = base
        cfg.osmdroidTileCache = File(base, "tiles")
        cfg.tileFileSystemCacheMaxBytes = 800L * 1024 * 1024
        cfg.tileFileSystemCacheTrimBytes = 700L * 1024 * 1024
    }

    fun isTopo(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("topo", true)

    fun toggle(c: Context): Boolean {
        val v = !isTopo(c)
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("topo", v).apply()
        return v
    }

    fun apply(c: Context, map: MapView) {
        map.setTileSource(if (isTopo(c)) TileSourceFactory.OpenTopo else TileSourceFactory.MAPNIK)
        map.setMultiTouchControls(true)
        map.zoomController.setVisibility(
            org.osmdroid.views.CustomZoomButtonsController.Visibility.NEVER
        )
    }

    fun pin(c: Context, color: Int): Drawable? =
        ContextCompat.getDrawable(c, R.drawable.ic_pin)?.mutate()?.apply { setTint(color) }
}
