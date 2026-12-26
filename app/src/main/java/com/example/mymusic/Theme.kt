package com.example.mymusic

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView

private fun mix(a: Int, b: Int, amount: Float): Int {
    fun part(x: Int, y: Int) = (x + (y - x) * amount).toInt()
    return Color.rgb(part(Color.red(a), Color.red(b)), part(Color.green(a), Color.green(b)), part(Color.blue(a), Color.blue(b)))
}

private fun lift(bg: Int) = mix(bg, Color.WHITE, 0.09f)

/** The colour of cards, menus and the mini player, matched to the background. */
fun surface(c: Context) = lift(c.getSharedPreferences("library", 0).getInt("bg", 0xFF0B0B0F.toInt()))

/** Text that stays readable on the given colour. */
fun textOn(color: Int) =
    if (Color.red(color) * 299 + Color.green(color) * 587 + Color.blue(color) * 114 > 150_000) Color.BLACK else Color.WHITE

/** Full-screen theme picker with a live preview. Nothing changes until you press Apply. */
fun Activity.themeStudio() {
    fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    val prefs = getSharedPreferences("library", 0)
    var accent = prefs.getInt("accent", 0xFF1DB954.toInt())
    var bg = prefs.getInt("bg", 0xFF0B0B0F.toInt())
    val dialog = Dialog(this, android.R.style.Theme_Material_NoActionBar)

    fun shape(color: Int, radius: Int, ring: Boolean = false) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radius).toFloat()
        if (ring) setStroke(dp(3), Color.WHITE)
    }
    fun text(value: String, size: Float, color: Int = Color.WHITE, bold: Boolean = false) = TextView(this).also {
        it.text = value; it.textSize = size; it.setTextColor(color)
        if (bold) it.typeface = Typeface.DEFAULT_BOLD
    }
    fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

    fun hex(value: String) = Color.parseColor(value)
    val presets = listOf(
        Triple("Forest", hex("#1DB954"), hex("#0B0B0F")), Triple("Ocean", hex("#29B6F6"), hex("#0A192F")),
        Triple("Grape", hex("#B388FF"), hex("#171020")), Triple("Rose", hex("#FF4081"), hex("#2A0F1C")),
        Triple("Ember", hex("#FF9800"), hex("#1C1208")), Triple("Cherry", hex("#F44336"), hex("#1A0808")),
        Triple("Mono", hex("#FFFFFF"), hex("#000000")), Triple("Gold", hex("#FFD54F"), hex("#000000")))
    val accents = listOf("#1DB954", "#00BFA5", "#29B6F6", "#5C6BC0", "#B388FF", "#FF4081", "#F44336",
        "#FF9800", "#FFD54F", "#FFFFFF").map(::hex)
    val backgrounds = listOf<Pair<String, () -> Int>>(
        "Pure black" to { Color.BLACK }, "Charcoal" to { hex("#0B0B0F") }, "Slate" to { hex("#151A21") },
        "Midnight" to { hex("#0A192F") }, "Match accent" to { mix(Color.BLACK, accent, 0.11f) })

    val page = column().apply { fitsSystemWindows = true; setPadding(dp(16), dp(8), dp(16), dp(12)) }
    val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
    top.addView(text("Theme", 26f, bold = true), LinearLayout.LayoutParams(0, -2, 1f))
    top.addView(text("✕", 22f).apply { setPadding(dp(12), dp(8), dp(12), dp(8)); setOnClickListener { dialog.dismiss() } })
    page.addView(top)
    val preview = column().apply { setPadding(dp(16), dp(14), dp(16), dp(14)) }
    page.addView(preview, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
    val choices = column()
    val scroller = ScrollView(this).apply { addView(choices) }
    page.addView(scroller, LinearLayout.LayoutParams(-1, 0, 1f))
    val done = text("Apply", 17f, bold = true).apply { gravity = Gravity.CENTER; setPadding(0, dp(15), 0, dp(15)) }
    page.addView(done, -1, -2)

    fun drawPreview() {
        window.statusBarColor = bg
        page.setBackgroundColor(bg)
        preview.removeAllViews()
        preview.background = shape(bg, 20).apply { setStroke(dp(1), 0x44FFFFFF) }
        preview.addView(text("Good evening", 20f, bold = true))
        val song = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(10), 0, dp(10)) }
        song.addView(View(this).apply { background = shape(lift(bg), 10) }, dp(40), dp(40))
        val words = column().apply { setPadding(dp(12), 0, 0, 0) }
        words.addView(text("The song playing now", 15f, accent))
        words.addView(text("Artist", 12f, Color.GRAY))
        song.addView(words)
        preview.addView(song)
        preview.addView(View(this).apply { background = shape(accent, 2) }, LinearLayout.LayoutParams(dp(150), dp(3)))
        val mini = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; background = shape(lift(bg), 18); setPadding(dp(14), dp(8), dp(8), dp(8))
        }
        mini.addView(text("Mini player", 14f), LinearLayout.LayoutParams(0, -2, 1f))
        mini.addView(text("▶", 14f, textOn(accent)).apply { gravity = Gravity.CENTER; background = shape(accent, 18) }, dp(36), dp(36))
        preview.addView(mini, -1, -2)
        done.background = shape(accent, 24)
        done.setTextColor(textOn(accent))
    }

    fun drawChoices() {
        choices.removeAllViews()
        fun heading(value: String) =
            choices.addView(text(value, 15f, Color.LTGRAY, true).apply { setPadding(dp(2), dp(18), 0, dp(10)) })
        fun strip(fill: (LinearLayout) -> Unit) {
            val row = LinearLayout(this)
            fill(row)
            choices.addView(HorizontalScrollView(this).apply { addView(row); isHorizontalScrollBarEnabled = false })
        }
        fun redraw() {
            drawPreview()
            // keep the strips where they are
            val places = (0 until choices.childCount).map { (choices.getChildAt(it) as? HorizontalScrollView)?.scrollX ?: 0 }
            drawChoices()
            choices.post { places.forEachIndexed { i, x -> (choices.getChildAt(i) as? HorizontalScrollView)?.scrollX = x } }
        }

        heading("Ready-made")
        strip { row ->
            for ((name, a, b) in presets) {
                val tile = column().apply {
                    gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(12), dp(12), dp(12), dp(10))
                    background = shape(b, 16, accent == a && bg == b).apply { if (!(accent == a && bg == b)) setStroke(dp(1), 0x44FFFFFF) }
                    setOnClickListener { accent = a; bg = b; redraw() }
                }
                tile.addView(View(this).apply { background = shape(a, 18) }, dp(36), dp(36))
                tile.addView(text(name, 12f).apply { setPadding(0, dp(8), 0, 0) })
                row.addView(tile, LinearLayout.LayoutParams(dp(80), -2).apply { marginEnd = dp(10) })
            }
        }

        heading("Accent colour")
        // picking a colour keeps a matching background matching
        fun pick(color: Int) {
            val matching = bg == mix(Color.BLACK, accent, 0.11f)
            accent = color
            if (matching) bg = backgrounds.last().second()
        }
        strip { row ->
            for (color in accents) row.addView(View(this).apply {
                background = shape(color, 22, color == accent)
                setOnClickListener { pick(color); redraw() }
            }, LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(10) })
        }
        choices.addView(text("Or slide for any colour", 12f, Color.GRAY).apply { setPadding(dp(2), dp(12), 0, dp(4)) })
        val hues = IntArray(361) { Color.HSVToColor(floatArrayOf(it.toFloat(), 0.75f, 1f)) }
        choices.addView(SeekBar(this).apply {
            max = 360
            progress = FloatArray(3).also { Color.colorToHSV(accent, it) }[0].toInt()
            progressDrawable = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, hues)
                .apply { cornerRadius = dp(4).toFloat(); setSize(-1, dp(8)) }
            thumb = shape(Color.WHITE, 12).apply { setSize(dp(24), dp(24)) }
            splitTrack = false
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                    if (fromUser) { pick(hues[value]); drawPreview() }
                }
                override fun onStartTrackingTouch(bar: SeekBar) {}
                // the swatches catch up when you let go
                override fun onStopTrackingTouch(bar: SeekBar) = redraw()
            })
        }, -1, dp(36))

        heading("Background")
        strip { row ->
            for ((name, color) in backgrounds) row.addView(text(name, 14f).apply {
                setPadding(dp(18), dp(12), dp(18), dp(12))
                background = shape(color(), 22, color() == bg).apply { if (color() != bg) setStroke(dp(1), 0x44FFFFFF) }
                setOnClickListener { bg = color(); redraw() }
            }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) })
        }
    }

    done.setOnClickListener {
        prefs.edit().putInt("accent", accent).putInt("bg", bg).apply()
        dialog.dismiss()
        recreate()
    }
    val before = window.statusBarColor
    dialog.setOnDismissListener { window.statusBarColor = before }
    dialog.setContentView(page)
    dialog.window?.setBackgroundDrawable(ColorDrawable(bg))
    drawPreview()
    drawChoices()
    dialog.show()
}
