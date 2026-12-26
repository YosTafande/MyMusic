package com.example.mymusic

import android.app.Activity
import android.app.AlertDialog
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.provider.MediaStore
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.widget.Toast
import org.json.JSONObject
import java.net.URL
import kotlin.concurrent.thread

private const val WIDE = 1080
private const val TALL = 1350
private const val MOST = 6

/** Pick a few lines of a song and send them as a picture with its cover. */
fun Activity.lyricsCard(song: JSONObject) {
    val timing = Regex("""\[[\d:.]+]""")
    val lines = song.optString("lyrics").ifBlank { song.optString("synced") }
        .lines().map { it.replace(timing, "").trim() }.filter { it.isNotEmpty() }
    if (lines.isEmpty()) {
        Toast.makeText(this, "This song has no lyrics yet", Toast.LENGTH_SHORT).show()
        return
    }
    if (Build.VERSION.SDK_INT < 29) {
        Toast.makeText(this, "Lyrics cards need Android 10 or newer", Toast.LENGTH_LONG).show()
        return
    }
    val picked = BooleanArray(lines.size)
    val dialog = AlertDialog.Builder(this).setTitle("Pick up to $MOST lines")
        .setMultiChoiceItems(lines.toTypedArray(), picked) { box, i, on ->
            picked[i] = on
            if (picked.count { it } > MOST) {
                picked[i] = false
                (box as AlertDialog).listView.setItemChecked(i, false)
                Toast.makeText(this, "$MOST lines at most", Toast.LENGTH_SHORT).show()
            }
        }
        .setNegativeButton("Cancel", null)
        .setPositiveButton("Share") { _, _ ->
            val chosen = lines.filterIndexed { i, _ -> picked[i] }
            if (chosen.isEmpty()) Toast.makeText(this, "No lines picked", Toast.LENGTH_SHORT).show()
            else thread {
                try {
                    send(draw(song, chosen.joinToString("\n")))
                } catch (_: Exception) {
                    runOnUiThread { Toast.makeText(this, "Couldn't make the picture", Toast.LENGTH_SHORT).show() }
                }
            }
        }
    dialog.show()
}

private fun draw(song: JSONObject, words: String): Bitmap {
    val cover = try {
        URL(song.optString("art")).openStream().use(BitmapFactory::decodeStream)
    } catch (_: Exception) { null }
    val tint = cover?.let { Bitmap.createScaledBitmap(it, 1, 1, true).getPixel(0, 0) } ?: Color.rgb(60, 60, 90)
    fun darker(by: Float) = Color.rgb((Color.red(tint) * by).toInt(), (Color.green(tint) * by).toInt(), (Color.blue(tint) * by).toInt())

    val picture = Bitmap.createBitmap(WIDE, TALL, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(picture)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    paint.shader = LinearGradient(0f, 0f, 0f, TALL.toFloat(), darker(0.75f), darker(0.15f), Shader.TileMode.CLAMP)
    canvas.drawRect(0f, 0f, WIDE.toFloat(), TALL.toFloat(), paint)
    paint.shader = null

    if (cover != null) {
        val place = RectF(330f, 90f, 750f, 510f)
        canvas.save()
        canvas.clipPath(Path().apply { addRoundRect(place, 36f, 36f, Path.Direction.CW) })
        canvas.drawBitmap(cover, null, place, paint)
        canvas.restore()
    }

    fun layout(text: String, size: Float, color: Int, bold: Boolean): StaticLayout {
        val brush = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = size; this.color = color
            if (bold) typeface = Typeface.DEFAULT_BOLD
        }
        return StaticLayout.Builder.obtain(text, 0, text.length, brush, WIDE - 160)
            .setAlignment(Layout.Alignment.ALIGN_CENTER).build()
    }
    fun put(text: StaticLayout, top: Float) {
        canvas.save()
        canvas.translate(80f, top)
        text.draw(canvas)
        canvas.restore()
    }

    // long lines get smaller letters until they all fit
    val top = if (cover != null) 560f else 120f
    val room = 1130f - top
    var size = 62f
    var lyrics = layout(words, size, Color.WHITE, true)
    while (lyrics.height > room && size > 24f) {
        size -= 2f
        lyrics = layout(words, size, Color.WHITE, true)
    }
    put(lyrics, top + maxOf(0f, (room - lyrics.height) / 2))
    put(layout(song.getString("title"), 38f, Color.WHITE, true), 1170f)
    put(layout(song.optString("artist"), 32f, Color.LTGRAY, false), 1230f)
    return picture
}

/** Saves the card to Pictures/My Music, which also gives other apps a way to read it. */
private fun Activity.send(picture: Bitmap) {
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, "lyrics_${System.currentTimeMillis()}.png")
        put(MediaStore.Images.Media.MIME_TYPE, "image/png")
        put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/My Music")
    }
    val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)!!
    contentResolver.openOutputStream(uri)!!.use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
    val share = Intent(Intent.ACTION_SEND).setType("image/png")
        .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    runOnUiThread { startActivity(Intent.createChooser(share, "Share lyrics")) }
}
