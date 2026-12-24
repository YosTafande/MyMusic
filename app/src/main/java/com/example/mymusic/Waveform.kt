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

private const val BARS = 720
private const val SHOWN = 60

/** Decodes the song once and saves how loud each slice of it is. Call off the main thread. */
private fun levels(c: Context, uri: String): FloatArray {
    val cache = File(c.filesDir, "wave720_${uri.hashCode()}")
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

    /** Loudness (0 to 1) at the playing point. */
    fun level() = data[(progress * (BARS - 1)).toInt().coerceIn(0, BARS - 1)]

    override fun onDraw(canvas: Canvas) {
        val pad = height * 0.16f
        val step = (width - 2 * pad) / SHOWN
        val per = BARS / SHOWN
        val ball = pad + progress * (width - 2 * pad)
        for (i in 0 until SHOWN) {
            var loud = 0f
            for (k in 0 until per) loud += data[i * per + k] / per
            val half = minOf(height * 0.42f, step / 3 + loud * loud * height * 0.42f)
            val x = pad + i * step + step * 0.2f
            paint.color = if (x <= ball) accent else Color.argb(90, 255, 255, 255)
            canvas.drawRoundRect(x, height / 2f - half, x + step * 0.55f, height / 2f + half, step, step, paint)
        }
        paint.color = Color.WHITE
        canvas.drawCircle(ball, height / 2f, pad, paint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        parent.requestDisallowInterceptTouchEvent(true)
        val at = (event.x / width).coerceIn(0f, 1f)
        progress = at
        if (event.action == MotionEvent.ACTION_UP) onSeek(at)
        return true
    }
}

/** Flowing waves that swell and settle with the song's loudness. */
class FlowWave(context: Context, private val accent: Int, private val level: () -> Float, private val playing: () -> Boolean) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val path = android.graphics.Path()
    private var phase = 0f
    private var strength = 0f

    override fun onDraw(canvas: Canvas) {
        strength += ((if (playing()) level() else 0f) - strength) * 0.12f
        if (playing()) phase += 0.09f + strength * 0.12f
        for (layer in 0 until 3) {
            paint.color = accent
            paint.alpha = 255 - layer * 85
            paint.strokeWidth = (3 - layer) * resources.displayMetrics.density
            path.reset()
            for (i in 0..60) {
                val t = i / 60f
                val envelope = Math.sin(Math.PI * t).toFloat()
                val y = height / 2f + Math.sin(t * (9.0 + layer * 4) + phase * (1 + layer * 0.5)).toFloat() *
                    envelope * (2f + strength * height * 0.45f) / (1 + layer * 0.4f)
                if (i == 0) path.moveTo(0f, y) else path.lineTo(t * width, y)
            }
            canvas.drawPath(path, paint)
        }
        postInvalidateDelayed(33)
    }
}
