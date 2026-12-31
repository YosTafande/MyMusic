package com.example.mymusic

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import java.io.File

/** Keeps what went wrong when the app crashes, so it can be shown and shared next time. */
object CrashReport {
    private var watching = false
    private fun file(c: Context) = File(c.filesDir, "crash.txt")

    fun watch(c: Context) {
        if (watching) return
        watching = true
        val app = c.applicationContext
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                file(app).writeText("Android ${android.os.Build.VERSION.RELEASE}, ${android.os.Build.MODEL}\n" +
                    "${java.util.Date()}\n\n" + error.stackTraceToString().take(6000))
            } catch (_: Exception) { }
            before?.uncaughtException(thread, error)
        }
    }

    fun offer(a: Activity) {
        val saved = file(a)
        if (!saved.exists()) return
        val report = saved.readText()
        saved.delete()
        AlertDialog.Builder(a).setTitle("The app crashed last time").setMessage(report.take(600))
            .setNegativeButton("Close", null)
            .setPositiveButton("Share report") { _, _ ->
                a.startActivity(Intent.createChooser(
                    Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, report), "Share report"))
            }.show()
    }
}
