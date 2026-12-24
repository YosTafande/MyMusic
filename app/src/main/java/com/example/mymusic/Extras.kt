package com.example.mymusic

import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.util.Base64
import android.widget.RemoteViews
import android.widget.Toast
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.concurrent.thread

private fun store(c: Context) = c.getSharedPreferences("library", 0)

object Sound {
    private var eq: Equalizer? = null
    private var bass: BassBoost? = null

    var session = 0

    fun attach(c: Context, session: Int) {
        this.session = session
        try {
            eq = Equalizer(0, session)
            bass = BassBoost(0, session)
            apply(c)
        } catch (_: Exception) { }
    }

    private fun apply(c: Context) {
        try {
            val preset = store(c).getInt("preset", -1)
            eq?.enabled = preset >= 0
            if (preset >= 0) eq?.usePreset(preset.toShort())
            val strength = store(c).getInt("bass", 0)
            bass?.enabled = strength > 0
            if (strength > 0) bass?.setStrength(strength.toShort())
        } catch (_: Exception) { }
    }

    fun dialog(a: Activity) {
        val e = eq
        if (e == null) {
            Toast.makeText(a, "Play a song first. Some phones don't support this.", Toast.LENGTH_LONG).show()
            return
        }
        val presets = (0 until e.numberOfPresets).map { e.getPresetName(it.toShort()) }
        val items = listOf("Equalizer off", "Bass boost off", "Bass boost medium", "Bass boost strong") + presets
        a.sheet("Equalizer and bass", items.toTypedArray()) { i ->
            val edit = store(a).edit()
            when (i) {
                0 -> edit.putInt("preset", -1)
                1, 2, 3 -> edit.putInt("bass", (i - 1) * 500)
                else -> edit.putInt("preset", i - 4)
            }
            edit.apply()
            apply(a)
        }
    }
}

fun Activity.toolsMenu() {
    val fade = store(this).getBoolean("fade", false)
    val items = arrayOf("📁   Add a whole folder", "💾   Back up", "♻   Restore", "🎚   Equalizer and bass",
        if (fade) "🌊   Fade between songs: on" else "🌊   Fade between songs: off", "📊   This week's stats",
        "🏷   Better genres", "🎨   App colors")
    sheet("Tools", items) { i ->
        when (i) {
            0 -> startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), 4)
            1 -> startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/json")
                .putExtra(Intent.EXTRA_TITLE, "mymusic-backup.json"), 5)
            2 -> startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*"), 6)
            3 -> Sound.dialog(this)
            4 -> store(this).edit().putBoolean("fade", !fade).apply()
            5 -> stats()
            6 -> genresFromLastFm()
            else -> colors()
        }
    }
}

private fun Activity.genresFromLastFm() {
    val input = android.widget.EditText(this).apply { setText(Library.lastFmKey(this@genresFromLastFm)); hint = "Paste your API key" }
    AlertDialog.Builder(this).setTitle("Last.fm key (optional)").setView(input)
        .setPositiveButton("Update genres") { _, _ ->
            Library.setLastFmKey(this, input.text.toString().trim())
            Toast.makeText(this, "Updating genres. Keep the app open.", Toast.LENGTH_LONG).show()
            thread {
                var changed = 0
                for (song in Library.songs(this)) {
                    if (Library.betterGenre(this, song)) {
                        // reload so play counts changed meanwhile are kept
                        Library.songs(this).find { it.getString("uri") == song.getString("uri") }
                            ?.let { Library.save(this, it.put("genre", song.getString("genre"))); changed++ }
                    }
                    Thread.sleep(500)
                }
                runOnUiThread { Toast.makeText(this, "Updated $changed genres", Toast.LENGTH_LONG).show() }
            }
        }
        .setNegativeButton("Cancel", null).show()
}

private fun Activity.colors() {
    val names = arrayOf("Green accent", "Blue accent", "Purple accent", "Pink accent", "Orange accent",
        "Dark background", "Pure black background", "Navy background", "Plum background")
    val values = arrayOf("#1DB954", "#3D8BFF", "#A970FF", "#FF5C9A", "#FF8A3D", "#0B0B0F", "#000000", "#0B1426", "#1A0D1C")
    sheet("App colors", names) { i ->
        store(this).edit().putInt(if (i < 5) "accent" else "bg", android.graphics.Color.parseColor(values[i])).apply()
        recreate()
    }
}

private fun Activity.stats() {
    val since = System.currentTimeMillis() - 7 * 86_400_000L
    val log = JSONArray(store(this).getString("log", "[]"))
    val byUri = Library.songs(this).associateBy { it.getString("uri") }
    val played = (0 until log.length()).map { log.getJSONObject(it) }
        .filter { it.getLong("t") > since }.mapNotNull { byUri[it.getString("uri")] }
    fun top(key: String) = played.map { it.optString(key) }.filter { it.isNotEmpty() }
        .groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(5)
        .joinToString("\n") { "${it.key}: ${it.value}" }
    val lines = listOf("SONGS") + top("title").lines() + "ARTISTS" + top("artist").lines() + "GENRES" + top("genre").lines()
    sheet("📊   Last 7 days: ${played.size} plays", lines.toTypedArray()) { }
}

private fun Context.fileName(uri: Uri): String = try {
    contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        ?.use { if (it.moveToFirst()) it.getString(0) else "" } ?: ""
} catch (_: Exception) { "" }

/** Finds audio files in a folder and its subfolders. */
private fun Context.audioIn(tree: Uri, id: String): List<Uri> {
    val found = mutableListOf<Uri>()
    val columns = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
        DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_DISPLAY_NAME)
    contentResolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, id), columns, null, null, null)?.use {
        while (it.moveToNext()) {
            val child = it.getString(0)
            val type = it.getString(1) ?: ""
            val name = (it.getString(2) ?: "").lowercase()
            if (type == DocumentsContract.Document.MIME_TYPE_DIR) found.addAll(audioIn(tree, child))
            else if (type.startsWith("audio/") || name.endsWith(".m4a") || name.endsWith(".mp4"))
                found.add(DocumentsContract.buildDocumentUriUsingTree(tree, child))
        }
    }
    return found
}

/** Handles the folder, backup and restore pickers. */
fun Activity.handleTool(request: Int, data: Uri, changed: () -> Unit) {
    fun say(text: String) = runOnUiThread { Toast.makeText(this, text, Toast.LENGTH_LONG).show(); changed() }
    if (request == 4) contentResolver.takePersistableUriPermission(data, Intent.FLAG_GRANT_READ_URI_PERMISSION)
    thread {
        try {
            when (request) {
                4 -> {
                    val files = audioIn(data, DocumentsContract.getTreeDocumentId(data))
                    say("Found ${files.size} songs. Keep the app open while they're matched.")
                    importNew(files, changed)
                    say("Folder added")
                }
                5 -> {
                    val songs = JSONArray()
                    for (s in Library.songs(this)) {
                        s.put("file", fileName(Uri.parse(s.getString("uri"))))
                        val art = s.optString("art")
                        if (art.startsWith("file:")) File(Uri.parse(art).path!!).takeIf { it.exists() }
                            ?.let { s.put("cover", Base64.encodeToString(it.readBytes(), Base64.NO_WRAP)) }
                        songs.put(s)
                    }
                    val all = JSONObject().put("songs", songs).put("playlists", Library.playlists(this))
                        .put("log", store(this).getString("log", "[]"))
                    contentResolver.openOutputStream(data, "wt")!!.use { it.write(all.toString().toByteArray()) }
                    say("Backup saved")
                }
                6 -> {
                    val all = JSONObject(contentResolver.openInputStream(data)!!.use { it.readBytes().decodeToString() })
                    val here = Library.songs(this).associate { fileName(Uri.parse(it.getString("uri"))) to it.getString("uri") }
                    val moved = mutableMapOf<String, String>()
                    val songs = all.getJSONArray("songs")
                    for (i in 0 until songs.length()) {
                        val s = songs.getJSONObject(i)
                        val uri = here[s.optString("file")] ?: continue
                        moved[s.getString("uri")] = uri
                        s.put("uri", uri)
                        if (s.has("cover")) {
                            val f = File(filesDir, "art${uri.hashCode()}_${System.currentTimeMillis()}")
                            f.writeBytes(Base64.decode(s.getString("cover"), Base64.NO_WRAP))
                            s.put("art", Uri.fromFile(f).toString())
                            s.remove("cover")
                        }
                        Library.save(this, s)
                    }
                    val lists = Library.playlists(this)
                    val saved = all.getJSONObject("playlists")
                    for (name in saved.keys()) {
                        val a = saved.getJSONArray(name)
                        lists.put(name, JSONArray((0 until a.length()).mapNotNull { moved[a.getString(it)] }))
                    }
                    Library.savePlaylists(this, lists)
                    var log = all.optString("log", "[]")
                    for ((from, to) in moved) log = log.replace(JSONObject.quote(from), JSONObject.quote(to))
                    store(this).edit().putString("log", log).apply()
                    say("Restored ${moved.size} of ${songs.length()} songs")
                }
            }
        } catch (_: Exception) { say("That didn't work") }
    }
}

class MusicWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = draw(context, "My Music", false)

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        val action = intent.action ?: return
        if (!action.startsWith("mymusic.")) return
        val app = context.applicationContext
        val pending = goAsync()
        val future = MediaController.Builder(app, SessionToken(app, ComponentName(app, PlaybackService::class.java))).buildAsync()
        future.addListener({
            try {
                val p = future.get()
                if (p.mediaItemCount == 0) {
                    val all = Library.songs(app)
                    val (uri, ms) = Library.lastSong(app)
                    p.setMediaItems(all.map {
                        MediaItem.Builder().setMediaId(it.getString("uri")).setMediaMetadata(MediaMetadata.Builder()
                            .setTitle(it.getString("title")).setArtist(it.optString("artist")).build()).build()
                    }, maxOf(0, all.indexOfFirst { it.getString("uri") == uri }), ms)
                    p.prepare()
                }
                when (action) {
                    "mymusic.prev" -> p.seekToPreviousMediaItem()
                    "mymusic.next" -> p.seekToNextMediaItem()
                    else -> if (p.isPlaying) p.pause() else p.play()
                }
                android.os.Handler(app.mainLooper).postDelayed({ p.release(); pending.finish() }, 1500)
            } catch (_: Exception) { pending.finish() }
        }, app.mainExecutor)
    }

    companion object {
        fun draw(c: Context, title: String, playing: Boolean) {
            val views = RemoteViews(c.packageName, R.layout.widget)
            views.setTextViewText(R.id.w_title, title)
            val last = Library.lastSong(c).first
            val art = Library.songs(c).find { it.getString("uri") == last }?.optString("art") ?: ""
            var color = store(c).getInt("accent", 0xFF1DB954.toInt())
            if (art.startsWith("file:")) android.graphics.BitmapFactory.decodeFile(Uri.parse(art).path)?.let {
                color = android.graphics.Bitmap.createScaledBitmap(it, 1, 1, true).getPixel(0, 0)
            }
            views.setInt(R.id.w_root, "setBackgroundColor", (color and 0xFFFFFF) or 0x99000000.toInt())
            views.setImageViewResource(R.id.w_play,
                if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play)
            for ((id, action) in listOf(R.id.w_prev to "mymusic.prev", R.id.w_play to "mymusic.play", R.id.w_next to "mymusic.next"))
                views.setOnClickPendingIntent(id, PendingIntent.getBroadcast(c, 0,
                    Intent(c, MusicWidget::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE))
            AppWidgetManager.getInstance(c).updateAppWidget(ComponentName(c, MusicWidget::class.java), views)
        }
    }
}

private val importing = Any()

/** Adds only files that aren't in the library yet; existing songs are left as they are. */
private fun Activity.importNew(files: List<Uri>, changed: () -> Unit) = synchronized(importing) {
    val songs = Library.songs(this)
    val uris = songs.map { it.getString("uri") }.toSet()
    val names = songs.map { fileName(Uri.parse(it.getString("uri"))) }.toSet()
    for (uri in files) {
        if (uri.toString() in uris || fileName(uri) in names) continue
        val song = Library.read(this, uri)
        val old = song.optString("art")
        Library.match(song)
        Library.keepArt(this, song, old)
        Library.save(this, song)
        runOnUiThread { changed() }
        Thread.sleep(3000)
    }
}

@Volatile private var syncing = false

/** Looks in every folder you've added for new music, skipping songs you deleted. */
fun Activity.syncFolders(changed: () -> Unit) {
    if (syncing) return
    syncing = true
    thread {
        for (folder in contentResolver.persistedUriPermissions.map { it.uri }) {
            if (!DocumentsContract.isTreeUri(folder)) continue
            try {
                val removed = Library.removed(this)
                importNew(audioIn(folder, DocumentsContract.getTreeDocumentId(folder))
                    .filter { it.toString() !in removed }, changed)
            } catch (_: Exception) { }
        }
        syncing = false
    }
}

/** Writes lyrics by sending the song's audio to Groq's Whisper service with the user's own key. */
fun Activity.transcribe(song: JSONObject) {
    val box = android.widget.EditText(this).apply {
        setText(store(context).getString("groqKey", "")); hint = "Groq API key"; setSingleLine()
        inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
    }
    AlertDialog.Builder(this).setTitle("Write lyrics from audio")
        .setMessage("This uploads the song to Groq. Results can have mistakes and replace the current lyrics.")
        .setView(box).setNegativeButton("Cancel", null)
        .setPositiveButton("Start") { _, _ ->
            val key = box.text.toString().trim()
            store(this).edit().putString("groqKey", key).apply()
            Toast.makeText(this, "Listening… keep the app open", Toast.LENGTH_LONG).show()
            thread {
                val message = try { upload(song, key) } catch (_: Exception) { "Couldn't do that. Check your internet." }
                runOnUiThread { Toast.makeText(this, message, Toast.LENGTH_LONG).show() }
            }
        }.show()
}

private fun Activity.upload(song: JSONObject, key: String): String {
    val uri = Uri.parse(song.getString("uri"))
    val size = contentResolver.openAssetFileDescriptor(uri, "r")!!.use { it.length }
    if (size > 25_000_000) return "This file is over the 25 MB limit"
    val boundary = "mymusic${System.currentTimeMillis()}"
    val type = if (fileName(uri).lowercase().endsWith(".mp3")) "mp3" else "m4a"
    val link = java.net.URL("https://api.groq.com/openai/v1/audio/transcriptions").openConnection() as java.net.HttpURLConnection
    link.doOutput = true
    link.setRequestProperty("Authorization", "Bearer $key")
    link.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
    link.outputStream.use { out ->
        fun text(s: String) = out.write(s.toByteArray())
        for ((name, value) in listOf("model" to "whisper-large-v3", "response_format" to "verbose_json"))
            text("--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n")
        text("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"song.$type\"\r\n" +
            "Content-Type: application/octet-stream\r\n\r\n")
        contentResolver.openInputStream(uri)!!.use { it.copyTo(out) }
        text("\r\n--$boundary--\r\n")
    }
    if (link.responseCode == 401) return "Groq didn't accept that key"
    if (link.responseCode != 200) return "Groq returned error ${link.responseCode}"
    val parts = JSONObject(link.inputStream.use { it.readBytes().decodeToString() }).getJSONArray("segments")
    if (parts.length() == 0) return "No words were heard"
    val plain = StringBuilder()
    val timed = StringBuilder()
    for (i in 0 until parts.length()) {
        val part = parts.getJSONObject(i)
        val words = part.getString("text").trim()
        val start = part.getDouble("start")
        plain.appendLine(words)
        // Locale.US keeps the digits readable on phones set to Arabic
        timed.appendLine(String.format(java.util.Locale.US, "[%02d:%05.2f] %s", (start / 60).toInt(), start % 60, words))
    }
    val fresh = Library.songs(this).find { it.getString("uri") == song.getString("uri") } ?: return "Song was deleted"
    Library.save(this, fresh.put("lyrics", plain.toString()).put("synced", timed.toString()))
    return "Lyrics saved. Reopen the player to see them."
}

fun Activity.share(song: JSONObject) {
    startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("audio/*")
        .putExtra(Intent.EXTRA_STREAM, Uri.parse(song.getString("uri")))
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share song"))
}

/** A rounded menu that slides up from the bottom, matching the song menu. */
fun Activity.sheet(title: String, items: Array<String>, onPick: (Int) -> Unit) {
    val density = resources.displayMetrics.density
    fun px(v: Int) = (v * density).toInt()
    val dialog = android.app.Dialog(this, android.R.style.Theme_Material_Dialog_NoActionBar)
    val box = android.widget.LinearLayout(this).apply {
        orientation = android.widget.LinearLayout.VERTICAL; setPadding(px(16), px(16), px(16), px(20))
        background = android.graphics.drawable.GradientDrawable().apply {
            setColor(0xFF1C1C24.toInt()); cornerRadius = px(24).toFloat()
        }
    }
    fun round(color: Int, radius: Int) = android.graphics.drawable.GradientDrawable().apply {
        setColor(color); cornerRadius = px(radius).toFloat()
    }
    fun text(value: String, size: Float) = android.widget.TextView(this).apply {
        text = value; textSize = size; setTextColor(-1)
    }
    val accent = getSharedPreferences("library", 0).getInt("accent", 0xFF1DB954.toInt())
    box.addView(android.view.View(this).apply { background = round(0xFF77777F.toInt(), 3) },
        android.widget.LinearLayout.LayoutParams(px(40), px(5)).apply { gravity = android.view.Gravity.CENTER_HORIZONTAL })
    box.addView(text(title, 20f).apply { setPadding(px(6), px(14), 0, px(14)); typeface = android.graphics.Typeface.DEFAULT_BOLD })
    items.forEachIndexed { i, item ->
        val row = android.widget.LinearLayout(this).apply {
            gravity = android.view.Gravity.CENTER_VERTICAL; setPadding(px(12), px(10), px(12), px(10))
            background = round(0x12FFFFFF, 16)
            setOnClickListener { dialog.dismiss(); onPick(i) }
        }
        val parts = item.split("   ", limit = 2)
        if (parts.size == 2) row.addView(text(parts[0], 17f).apply {
            gravity = android.view.Gravity.CENTER
            background = round((accent and 0xFFFFFF) or 0x33000000, 14)
        }, px(40), px(40))
        row.addView(text(parts.last(), 16f).apply { setPadding(px(14), px(6), 0, px(6)) })
        box.addView(row, android.widget.LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(6) })
        row.alpha = 0f; row.translationY = px(16).toFloat()
        row.animate().alpha(1f).translationY(0f).setStartDelay(minOf(i, 8) * 30L).setDuration(180)
    }
    dialog.setContentView(android.widget.ScrollView(this).apply { addView(box) })
    dialog.window?.apply {
        setBackgroundDrawableResource(android.R.color.transparent)
        setGravity(android.view.Gravity.BOTTOM)
        attributes.windowAnimations = android.R.style.Animation_InputMethod
    }
    dialog.show()
    dialog.window?.setLayout(-1, -2)
}
