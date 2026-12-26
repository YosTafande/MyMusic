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

private const val BARS = 180
private const val SHOWN = 60

/** Listens to short pieces spread across the song, which is far quicker than decoding all of it. */
private fun levels(c: Context, uri: String, partly: (FloatArray) -> Unit): FloatArray {
    val cache = File(c.filesDir, "wave180_${uri.hashCode()}")
    if (cache.exists()) return cache.readText().split(",").map { it.toFloat() }.toFloatArray()
    val loud = FloatArray(BARS)
    fun scaled(): FloatArray {
        val top = loud.maxOrNull()?.coerceAtLeast(1f) ?: 1f
        return FloatArray(BARS) { loud[it] / top }
    }
    val source = MediaExtractor()
    var codec: MediaCodec? = null
    // the quick scan: short pieces from across the song
    try {
        source.setDataSource(c, Uri.parse(uri), null)
        val track = (0 until source.trackCount).first {
            source.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("audio/")
        }
        source.selectTrack(track)
        val format = source.getTrackFormat(track)
        val length = format.getLong(MediaFormat.KEY_DURATION)
        val decoder = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        codec = decoder
        decoder.configure(format, null, null, 0)
        decoder.start()
        val info = MediaCodec.BufferInfo()
        // resetting a decoder before it has answered once can lose its setup, leaving only silence
        var answered = false
        for (point in 0 until BARS) {
            source.seekTo(length * point / BARS, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            if (answered) decoder.flush()
            var sum = 0f
            var count = 0
            var heard = 0
            var tries = 0
            while (heard < 3 && tries++ < 40) {
                val input = decoder.dequeueInputBuffer(2000)
                if (input >= 0) {
                    val size = source.readSampleData(decoder.getInputBuffer(input)!!, 0)
                    if (size >= 0) {
                        decoder.queueInputBuffer(input, 0, size, source.sampleTime, 0)
                        source.advance()
                    } else decoder.queueInputBuffer(input, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                }
                val out = decoder.dequeueOutputBuffer(info, 5000)
                if (out >= 0 || out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) answered = true
                if (out >= 0) {
                    val pcm = decoder.getOutputBuffer(out)!!.order(ByteOrder.nativeOrder()).asShortBuffer()
                    for (i in 0 until pcm.limit() step 8) {
                        sum += Math.abs(pcm.get(i).toInt()).toFloat()
                        count++
                    }
                    decoder.releaseOutputBuffer(out, false)
                    heard++
                }
            }
            if (count > 0) loud[point] = sum / count
            if (point % 12 == 11) partly(scaled())
        }
    } catch (e: Exception) {
        android.util.Log.w("Waveform", "quick scan failed", e)
    } finally {
        codec?.release()
        source.release()
    }
    // some files give silence after every jump, so read those from start to end instead
    if (loud.count { it > 0f } < BARS / 2) wholeSong(c, uri).copyInto(loud)
    check(loud.any { it > 0f }) { "no sound could be read" }
    val result = scaled()
    val temp = File.createTempFile("wave", null, c.filesDir)
    temp.writeText(result.joinToString(","))
    temp.renameTo(cache)
    return result
}

/** Slower but dependable: decodes the whole song in order, without any jumping. */
private fun wholeSong(c: Context, uri: String): FloatArray {
    val source = MediaExtractor()
    var codec: MediaCodec? = null
    val heard = ArrayList<Float>()
    try {
        source.setDataSource(c, Uri.parse(uri), null)
        val track = (0 until source.trackCount).first {
            source.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("audio/")
        }
        source.selectTrack(track)
        val format = source.getTrackFormat(track)
        val decoder = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        codec = decoder
        decoder.configure(format, null, null, 0)
        decoder.start()
        val info = MediaCodec.BufferInfo()
        var fed = false
        var decimals = false
        var waits = 0
        // give up if the decoder stops answering
        while (waits < 200) {
            if (!fed) {
                val input = decoder.dequeueInputBuffer(2000)
                if (input >= 0) {
                    val size = source.readSampleData(decoder.getInputBuffer(input)!!, 0)
                    if (size >= 0) {
                        decoder.queueInputBuffer(input, 0, size, source.sampleTime, 0)
                        source.advance()
                    } else {
                        decoder.queueInputBuffer(input, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        fed = true
                    }
                }
            }
            val out = decoder.dequeueOutputBuffer(info, 5000)
            if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val made = decoder.outputFormat
                // 4 means the samples are decimals rather than whole numbers
                decimals = made.containsKey(MediaFormat.KEY_PCM_ENCODING) && made.getInteger(MediaFormat.KEY_PCM_ENCODING) == 4
            }
            if (out >= 0) {
                waits = 0
                val buffer = decoder.getOutputBuffer(out)!!
                buffer.position(info.offset)
                buffer.limit(info.offset + info.size)
                val bytes = buffer.slice().order(ByteOrder.nativeOrder())
                var sum = 0f
                var count = 0
                if (decimals) {
                    val pcm = bytes.asFloatBuffer()
                    for (i in 0 until pcm.limit() step 8) { sum += Math.abs(pcm.get(i)) * 32767f; count++ }
                } else {
                    val pcm = bytes.asShortBuffer()
                    for (i in 0 until pcm.limit() step 8) { sum += Math.abs(pcm.get(i).toInt()).toFloat(); count++ }
                }
                if (count > 0) heard.add(sum / count)
                decoder.releaseOutputBuffer(out, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            } else waits++
        }
    } finally {
        codec?.release()
        source.release()
    }
    // squeeze however many pieces were decoded into the number of bars
    return FloatArray(BARS) { bar ->
        if (heard.isEmpty()) return@FloatArray 0f
        val from = (bar.toLong() * heard.size / BARS).toInt()
        val to = maxOf(from + 1, ((bar + 1L) * heard.size / BARS).toInt())
        var sum = 0f
        for (i in from until to) sum += heard[i]
        sum / (to - from)
    }
}

/** A timeline shaped like the song. Tap or drag to seek. */
class WaveBar(context: Context, private val accent: Int, private val onSeek: (Float) -> Unit) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var data = FloatArray(BARS)
    private var wanted = ""
    var progress = 0f
        set(value) { field = value; invalidate() }

    private var loaded = "-"

    fun load(uri: String) {
        wanted = uri
        loaded = "-"
        data = FloatArray(BARS)
        invalidate()
        fun show(found: FloatArray) { post { if (wanted == uri) { data = found; invalidate() } } }
        thread {
            // the phone's decoder can be busy for a moment, so try twice before giving up
            for (attempt in 1..2) {
                try {
                    show(levels(context.applicationContext, uri) { show(it) })
                    post { if (wanted == uri) loaded = uri }
                    break
                } catch (e: Exception) {
                    android.util.Log.w("Waveform", "attempt $attempt failed", e)
                    if (attempt == 1) Thread.sleep(700)
                }
            }
        }
    }

    /** Reads a song's shape ahead of time, so it's ready when the song starts. */
    fun prepare(uri: String) {
        val app = context.applicationContext
        thread(priority = Thread.MIN_PRIORITY) { try { levels(app, uri) { } } catch (_: Exception) { } }
    }

    val ready get() = loaded == wanted

    /** How far to shift the lyric times so lines start where the sound rises after a pause. */
    fun lyricShift(times: List<Long>, duration: Long): Long {
        fun at(ms: Long) = data[(ms * BARS / duration).toInt().coerceIn(0, BARS - 1)]
        fun score(shift: Long) = times.sumOf { (at(it + shift + 300) - at(it + shift - 500)).toDouble() }
        val best = (-4000L..4000L step 250L).maxByOrNull { score(it) } ?: 0L
        // leave the times alone unless the evidence is clearly better
        return if (score(best) - score(0) > times.size * 0.05) best else 0L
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
