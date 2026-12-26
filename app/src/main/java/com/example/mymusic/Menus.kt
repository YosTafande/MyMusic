package com.example.mymusic

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray

private fun Activity.px(v: Int) = (v * resources.displayMetrics.density).toInt()

private fun Activity.text(value: String, size: Float, color: Int = Color.WHITE, bold: Boolean = false) =
    TextView(this).also {
        it.text = value; it.textSize = size; it.setTextColor(color)
        if (bold) it.typeface = Typeface.DEFAULT_BOLD
    }

private fun Activity.card(vararg colors: Int) =
    GradientDrawable(GradientDrawable.Orientation.TL_BR, colors).apply { cornerRadius = px(20).toFloat() }

/** A bottom panel with a handle and a title; returns it with the box to fill. */
private fun Activity.panel(title: String): Pair<Dialog, LinearLayout> {
    val dialog = Dialog(this, android.R.style.Theme_Material_Dialog_NoActionBar)
    val box = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setPadding(px(14), px(14), px(14), px(20))
        background = GradientDrawable().apply { setColor(surface(this@panel)); cornerRadius = px(28).toFloat() }
    }
    box.addView(View(this).apply { background = card(Color.GRAY, Color.GRAY) },
        LinearLayout.LayoutParams(px(40), px(5)).apply { gravity = Gravity.CENTER_HORIZONTAL })
    box.addView(text(title, 24f, bold = true).apply { setPadding(px(6), px(14), 0, px(14)) })
    dialog.setContentView(ScrollView(this).apply { addView(box) })
    return dialog to box
}

private fun Dialog.showAtBottom() {
    window?.setBackgroundDrawableResource(android.R.color.transparent)
    window?.setGravity(Gravity.BOTTOM)
    window?.attributes?.windowAnimations = android.R.style.Animation_InputMethod
    show()
    window?.setLayout(-1, -2)
}

/** Two columns of colourful tiles. Each item is "emoji|Title|short description". */
fun Activity.cards(title: String, items: List<String>, onPick: (Int) -> Unit) {
    val (dialog, box) = panel(title)
    val hues = intArrayOf(265, 210, 165, 30, 340, 120, 290, 190)
    var row = LinearLayout(this)
    items.forEachIndexed { i, item ->
        val (emoji, name, about) = item.split("|")
        if (i % 2 == 0) { row = LinearLayout(this); box.addView(row, -1, -2) }
        val tile = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(px(14), px(14), px(14), px(14))
            val hue = hues[i % hues.size].toFloat()
            background = card(Color.HSVToColor(floatArrayOf(hue, 0.65f, 0.55f)), Color.HSVToColor(floatArrayOf(hue, 0.7f, 0.25f)))
            setOnClickListener { dialog.dismiss(); onPick(i) }
        }
        tile.addView(text(emoji, 28f))
        tile.addView(text(name, 16f, bold = true).apply { setPadding(0, px(8), 0, px(2)) })
        tile.addView(text(about, 12f, 0xCCFFFFFF.toInt()).apply { minLines = 2 })
        row.addView(tile, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(px(5), px(5), px(5), px(5)) })
    }
    if (items.size % 2 == 1) row.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f).apply { setMargins(px(5), 0, px(5), 0) })
    dialog.showAtBottom()
}

/** The last 7 days: totals, streak and ranked bars. */
fun Activity.statsScreen() {
    val (dialog, box) = panel("Your week")
    val accent = getSharedPreferences("library", 0).getInt("accent", 0xFF1DB954.toInt())
    val log = JSONArray(getSharedPreferences("library", 0).getString("log", "[]"))
    val entries = (0 until log.length()).map { log.getJSONObject(it) }
    val byUri = Library.songs(this).associateBy { it.getString("uri") }
    val since = System.currentTimeMillis() - 7 * 86_400_000L
    val played = entries.filter { it.getLong("t") > since }.mapNotNull { byUri[it.getString("uri")] }

    // days in a row with something played, counting back from today (history covers 14 days)
    fun day(ms: Long) = (ms + java.util.TimeZone.getDefault().getOffset(ms)) / 86_400_000L
    val days = entries.map { day(it.getLong("t")) }.toSet()
    var streak = 0
    var check = day(System.currentTimeMillis())
    while (check in days) { streak++; check-- }

    val totals = LinearLayout(this)
    fun total(value: String, name: String) {
        val tile = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(0, px(16), 0, px(16))
            background = card((accent and 0xFFFFFF) or 0x66000000, (accent and 0xFFFFFF) or 0x22000000)
        }
        tile.addView(text(value, 26f, bold = true).apply { gravity = Gravity.CENTER })
        tile.addView(text(name, 12f, Color.LTGRAY).apply { gravity = Gravity.CENTER })
        totals.addView(tile, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(px(4), 0, px(4), 0) })
    }
    total("${played.size}", "plays")
    total("${played.sumOf { it.optInt("seconds") } / 60}", "minutes")
    total(if (streak >= 14) "14+" else "$streak", "day streak")
    box.addView(totals, -1, -2)

    fun ranking(title: String, key: String) {
        val top = played.map { it.optString(key) }.filter { it.isNotEmpty() }
            .groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(5)
        if (top.isEmpty()) return
        box.addView(text(title, 17f, bold = true).apply { setPadding(px(6), px(20), 0, px(8)) })
        for (entry in top) {
            box.addView(text("${entry.key}  ·  ${entry.value}", 14f).apply { maxLines = 1; setPadding(px(6), px(6), 0, px(4)) })
            val track = LinearLayout(this).apply { weightSum = top[0].value.toFloat() }
            track.addView(View(this).apply { background = card(accent, accent) },
                LinearLayout.LayoutParams(0, px(8), entry.value.toFloat()))
            box.addView(track, -1, -2)
        }
    }
    ranking("Top songs", "title")
    ranking("Top artists", "artist")
    ranking("Top genres", "genre")
    if (played.isEmpty()) box.addView(text("Finish a few songs and they’ll show up here.", 14f, Color.GRAY)
        .apply { setPadding(px(6), px(20), 0, 0) })
    dialog.showAtBottom()
}
