package com.example.mymusic

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView

private var bar: PopupWindow? = null

fun hideUndo() {
    try { bar?.dismiss() } catch (_: Exception) { }
    bar = null
}

/** A short message with an Undo button that goes away by itself. */
fun Activity.undo(anchor: View, message: String, action: () -> Unit) {
    hideUndo()
    fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    val row = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL; setPadding(dp(18), dp(4), dp(6), dp(4))
        background = GradientDrawable().apply { setColor(surface(this@undo)); cornerRadius = dp(18).toFloat(); setStroke(dp(1), 0x44FFFFFF) }
    }
    row.addView(TextView(this).apply { text = message; textSize = 14f; setTextColor(Color.WHITE) },
        LinearLayout.LayoutParams(0, -2, 1f))
    row.addView(TextView(this).apply {
        text = "Undo"; textSize = 15f; typeface = Typeface.DEFAULT_BOLD; setPadding(dp(16), dp(14), dp(16), dp(14))
        setTextColor(getSharedPreferences("library", 0).getInt("accent", 0xFF1DB954.toInt()))
        setOnClickListener { hideUndo(); action() }
    })
    val popup = PopupWindow(row, resources.displayMetrics.widthPixels - dp(32), -2)
    bar = popup
    popup.showAtLocation(anchor, Gravity.BOTTOM, 0, dp(110))
    anchor.postDelayed({ if (bar === popup) hideUndo() }, 4000)
}
