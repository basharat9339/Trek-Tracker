package com.basharat.trektracker

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import kotlin.math.roundToInt

class HistoryActivity : AppCompatActivity() {

    private lateinit var list: ListView
    private lateinit var empty: TextView
    private lateinit var totals: TextView
    private var treks: List<Trek> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_history)
        title = "My treks"
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        list = findViewById(R.id.list)
        empty = findViewById(R.id.tvEmpty)
        totals = findViewById(R.id.tvTotals)

        list.setOnItemClickListener { _, _, pos, _ ->
            startActivity(Intent(this, TrekDetailActivity::class.java).putExtra("id", treks[pos].id))
        }
        list.setOnItemLongClickListener { _, _, pos, _ ->
            val t = treks[pos]
            AlertDialog.Builder(this)
                .setTitle("Delete trek?")
                .setMessage("“${t.name}” will be deleted permanently.")
                .setPositiveButton("Delete") { _, _ -> TrekStore.delete(this, t.id); load() }
                .setNegativeButton("Cancel", null)
                .show()
            true
        }
    }

    override fun onResume() {
        super.onResume()
        load()
    }

    private fun load() {
        treks = TrekStore.list(this)
        empty.visibility = if (treks.isEmpty()) View.VISIBLE else View.GONE
        list.visibility = if (treks.isEmpty()) View.GONE else View.VISIBLE

        val totalDist = treks.sumOf { it.distance }
        val totalUp = treks.sumOf { it.climb.first }
        totals.text = "${treks.size} treks  ·  ${TrekMath.fmtDist(totalDist)}  ·  ↑ ${totalUp.roundToInt()} m climbed"

        list.adapter = object : ArrayAdapter<Trek>(
            this, android.R.layout.simple_list_item_2, android.R.id.text1, treks
        ) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val v = super.getView(position, convertView, parent)
                val t = treks[position]
                v.findViewById<TextView>(android.R.id.text1).text = t.name
                v.findViewById<TextView>(android.R.id.text2).text =
                    TrekMath.fmtDate(t.startTime) + "  ·  " + TrekMath.fmtDist(t.distance) +
                            "  ·  ↑ " + t.climb.first.roundToInt() + " m  ·  " + TrekMath.fmtDur(t.duration) +
                            (if (t.waypoints.isNotEmpty()) "  ·  ${t.waypoints.size} wpt" else "")
                return v
            }
        }
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }
}
