package com.example.mymusic

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.view.MotionEvent
import android.view.View
import java.io.File
import java.nio.ByteOrder
import kotlin.concurrent.thread

private const val BARS = 90

/** Decodes the song once and saves how loud each slice of it is. Call off the main thread. */
private fun levels(c: Context, uri: String): FloatArray {
    val cache = File(c.filesDir, "wave${uri.hashCode()}")
    if (cache.exists()) return cache.readText().split(",").map { it.toFloat() }.toFloatArray()
    val sum = FloatArray(BARS)
    val count = IntArray(BARS)
    val source = MediaExtractor()
    var codec: MediaCodec? = null
    try {
        source.setDataSource(c, Uri.parse(uri), null)
        val track = (0 until source.trackCount).first {
            source.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("audio/")
        }
        source.selectTrack(track)
        val format = source.getTrackFormat(track)
        val length = format.getLong(MediaFormat.KEY_DURATION).coerceAtLeast(1L)
        val decoder = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        codec = decoder
        decoder.configure(format, null, null, 0)
        decoder.start()
        val info = MediaCodec.BufferInfo()
        var fed = false
        var idle = 0
        while (idle < 200) {
            if (!fed) {
                val i = decoder.dequeueInputBuffer(5000)
                if (i >= 0) {
                    val size = source.readSampleData(decoder.getInputBuffer(i)!!, 0)
                    if (size < 0) {
                        decoder.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        fed = true
                    } else {
                        decoder.queueInputBuffer(i, 0, size, source.sampleTime, 0)
                        source.advance()
                    }
                }
            }
            val out = decoder.dequeueOutputBuffer(info, 5000)
            if (out < 0) { idle++; continue }
            idle = 0
            val pcm = decoder.getOutputBuffer(out)!!.order(ByteOrder.nativeOrder()).asShortBuffer()
            val bar = (info.presentationTimeUs * BARS / length).toInt().coerceIn(0, BARS - 1)
            for (s in 0 until pcm.limit() step 32) {
                sum[bar] += Math.abs(pcm.get(s).toInt()).toFloat()
                count[bar]++
            }
            decoder.releaseOutputBuffer(out, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
        }
    } finally {
        codec?.release()
        source.release()
    }
    val average = FloatArray(BARS) { if (count[it] == 0) 0f else sum[it] / count[it] }
    val top = average.maxOrNull()?.coerceAtLeast(1f) ?: 1f
    val result = FloatArray(BARS) { average[it] / top }
    cache.writeText(result.joinToString(","))
    return result
}

/** A timeline shaped like the song. Tap or drag to seek. */
class WaveBar(context: Context, private val accent: Int, private val onSeek: (Float) -> Unit) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var data = FloatArray(BARS)
    private var wanted = ""
    var progress = 0f
        set(value) { field = value; invalidate() }

    fun load(uri: String) {
        wanted = uri
        data = FloatArray(BARS)
        invalidate()
        thread {
            try {
                val found = levels(context.applicationContext, uri)
                post { if (wanted == uri) { data = found; invalidate() } }
            } catch (_: Exception) { }
        }
    }

    override fun onDraw(canvas: Canvas) {
        val step = width / BARS.toFloat()
        val now = (progress * BARS).toInt()
        for (i in 0 until BARS) {
            // the bars at the playing point swell a little
            val swell = if (Math.abs(i - now) <= 1) 1.25f else 1f
            val half = minOf(height / 2f, step / 2 + data[i] * data[i] * height * 0.45f * swell)
            paint.color = if (i <= now) accent else Color.argb(90, 255, 255, 255)
            val left = i * step + step * 0.2f
            canvas.drawRoundRect(left, height / 2f - half, left + step * 0.6f, height / 2f + half, step, step, paint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        parent.requestDisallowInterceptTouchEvent(true)
        val at = (event.x / width).coerceIn(0f, 1f)
        progress = at
        if (event.action == MotionEvent.ACTION_UP) onSeek(at)
        return true
    }
}
