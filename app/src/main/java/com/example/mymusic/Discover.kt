package com.example.mymusic

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.view.Gravity
import android.view.WindowManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/*
 * Songs you don't have yet, by artists like the ones you listen to.
 * Suggestions come from Deezer. Full songs play in YouTube's own player, which has to stay
 * visible: nothing is downloaded, and it stops when you leave.
 */

private class Found(val title: String, val artist: String, val cover: String, val because: String, val arabic: Boolean) {
    val id = key(title, artist)
    val words get() = "$artist $title"
}

private val arabicLetters = Regex("[\\u0600-\\u06FF]")
private fun mainArtist(name: String) = name.split(" - ", ",", "&", "،").first().trim()
private fun plain(text: String) = text.lowercase().replace(Regex("""\(.*?\)|\[.*?]"""), "").replace(Regex("""[^\p{L}\p{N}]+"""), "")
private fun key(title: String, artist: String) = plain(title) + "|" + plain(mainArtist(artist))

private fun json(url: String): JSONObject {
    val link = URL(url).openConnection() as HttpURLConnection
    link.connectTimeout = 8000
    link.readTimeout = 8000
    val stream = if (link.responseCode < 400) link.inputStream else link.errorStream
    return JSONObject(stream.use { it.readBytes().decodeToString() })
}

private fun JSONObject.items(name: String = "data") = optJSONArray(name)?.let { a -> List(a.length()) { a.getJSONObject(it) } } ?: emptyList()

private fun Activity.store() = getSharedPreferences("library", 0)
private fun Activity.notForMe(): Set<String> = store().getStringSet("notForMe", emptySet())!!

/** About seven in ten in the language of `playing`, or as your library leans when nothing is. */
private fun Activity.find(playing: JSONObject?): List<Found> {
    val songs = Library.songs(this)
    val have = songs.map { key(it.optString("title"), it.optString("artist")) }.toSet()
    // "alt" is the name as the store writes it, often in the other alphabet
    val haveAlt = songs.map { key(it.optString("title"), it.optString("alt")) }.toSet()
    fun arabic(s: JSONObject) = arabicLetters.containsMatchIn(
        s.optString("lyrics").ifEmpty { s.optString("title") + s.optString("artist") })
    fun worth(s: JSONObject) = s.optInt("plays") + 3 * s.optInt("liked") + 5 * s.optInt("adored") -
        s.optInt("skips") / 2 - 5 * s.optInt("disliked")

    val artists = songs.filter { mainArtist(it.optString("artist")).isNotEmpty() }
        .groupBy { mainArtist(it.optString("artist")) }
        .map { (name, own) -> Triple(name, own.sumOf { worth(it) }, own.count { arabic(it) } * 2 > own.size) }
        .filter { it.second > 0 }.sortedByDescending { it.second }
    val wantArabic = playing?.let { arabic(it) } ?: (songs.count { arabic(it) } * 2 > songs.size)
    // a different handful of your favourites each time
    val seeds = artists.filter { it.third == wantArabic }.take(15).shuffled().take(5) +
        artists.filter { it.third != wantArabic }.take(10).shuffled().take(2)

    val hidden = notForMe()
    val found = mutableListOf<Found>()
    var reached = false
    for ((name, _, isArabic) in seeds) try {
        val hit = json("https://api.deezer.com/search/artist?limit=1&q=" + Uri.encode(name)).items().firstOrNull()
        reached = true
        if (hit == null) continue
        val near = json("https://api.deezer.com/artist/${hit.getLong("id")}/related?limit=12").items().shuffled().take(3)
        for (other in near + hit) {
            val top = json("https://api.deezer.com/artist/${other.getLong("id")}/top?limit=8").items()
            found += top.map {
                val artist = it.getJSONObject("artist").getString("name")
                Found(it.getString("title"), artist, it.optJSONObject("album")?.optString("cover_medium") ?: "",
                    name, isArabic || arabicLetters.containsMatchIn(it.getString("title") + artist))
            }.filter { it.id !in have && it.id !in haveAlt && it.id !in hidden }.shuffled().take(2)
        }
    } catch (_: Exception) { }
    check(reached || seeds.isEmpty()) { "offline" }

    val (same, other) = found.distinctBy { it.id }.shuffled().partition { it.arabic == wantArabic }
    val first = same.toMutableList()
    val second = other.toMutableList()
    return List(minOf(30, first.size + second.size)) { i ->
        val useSame = second.isEmpty() || (first.isNotEmpty() && i % 10 !in listOf(2, 5, 8))
        if (useSame) first.removeAt(0) else second.removeAt(0)
    }
}

private fun Activity.px(v: Int) = (v * resources.displayMetrics.density).toInt()

private fun Activity.words(value: String, size: Float, color: Int = Color.WHITE, onTap: (() -> Unit)? = null) =
    TextView(this).apply {
        text = value; textSize = size; setTextColor(color); setPadding(px(8), px(6), px(8), px(6))
        if (onTap != null) setOnClickListener { onTap() }
    }

private fun Activity.page(): Pair<Dialog, LinearLayout> {
    val dialog = Dialog(this, android.R.style.Theme_Material_NoActionBar)
    val box = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; fitsSystemWindows = true
        setBackgroundColor(store().getInt("bg", Color.parseColor("#0B0B0F")))
        setPadding(px(14), px(8), px(14), 0)
    }
    dialog.setContentView(box)
    return dialog to box
}

private fun Activity.accent() = store().getInt("accent", 0xFF1DB954.toInt())

/** The Discover screen. `pause` stops the app's own music before a video starts. */
fun Activity.discover(playing: JSONObject?, pause: () -> Unit) {
    val (dialog, box) = page()
    val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
    top.addView(words("Discover", 26f).apply { typeface = Typeface.DEFAULT_BOLD }, LinearLayout.LayoutParams(0, -2, 1f))
    val rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    val covers = java.util.concurrent.Executors.newFixedThreadPool(3)
    var list = listOf<Found>()
    var round = 0

    fun draw() {
        rows.removeAllViews()
        for (song in list) {
            val row = LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL; setPadding(0, px(8), 0, px(8))
                setOnClickListener { play(list, list.indexOf(song), pause) }
            }
            val art = ImageView(this)
            if (song.cover.isNotEmpty() && !covers.isShutdown) covers.execute {
                try {
                    val picture = URL(song.cover).openStream().use { BitmapFactory.decodeStream(it) }
                    runOnUiThread { art.setImageBitmap(picture) }
                } catch (_: Exception) { }
            }
            row.addView(art, px(52), px(52))
            val names = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            names.addView(words(song.title, 15f).apply { maxLines = 1; setPadding(px(10), 0, 0, 0) })
            names.addView(words("${song.artist}  ·  like ${song.because}", 12f, Color.GRAY)
                .apply { maxLines = 1; setPadding(px(10), 0, 0, 0) })
            row.addView(names, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(words("✕", 18f, Color.GRAY) {
                store().edit().putStringSet("notForMe", notForMe() + song.id).apply()
                list = list.filter { it.id != song.id }
                draw()
            }.apply { gravity = Gravity.CENTER }, px(44), px(52))
            rows.addView(row)
        }
    }

    fun load() {
        val mine = ++round
        rows.removeAllViews()
        rows.addView(words("Looking for songs you don't have…", 15f, Color.GRAY))
        thread {
            val result = try { find(playing) } catch (_: Exception) { null }
            runOnUiThread {
                if (mine != round || !dialog.isShowing) return@runOnUiThread
                list = result ?: emptyList()
                draw()
                if (list.isEmpty()) rows.addView(words(if (result == null) "Couldn't connect. Check your internet."
                    else "Nothing yet. Play or heart a few songs, then try again.", 15f, Color.GRAY))
            }
        }
    }

    top.addView(words("↻", 24f, accent()) { load() })
    top.addView(words("YouTube key", 14f, Color.LTGRAY) { askKey() })
    top.addView(words("Done", 15f, accent()) { dialog.dismiss() })
    box.addView(top)
    box.addView(ScrollView(this).apply { addView(rows) }, LinearLayout.LayoutParams(-1, 0, 1f))
    dialog.setOnDismissListener { covers.shutdownNow() }
    dialog.show()
    load()
}

/** Your own free key, kept only on this phone and left out of backups. */
private fun Activity.askKey(then: () -> Unit = {}) {
    val input = EditText(this).apply { setText(store().getString("ytKey", "")); hint = "Paste your API key"; setSingleLine() }
    AlertDialog.Builder(this).setTitle("YouTube API key")
        .setMessage("Needed to play full songs here. It's free: open console.cloud.google.com, make a project, " +
            "turn on \"YouTube Data API v3\", then Credentials > Create API key. It allows about 100 searches a day.")
        .setView(input).setNegativeButton("Cancel", null)
        .setPositiveButton("Save") { _, _ ->
            store().edit().putString("ytKey", input.text.toString().trim()).apply()
            then()
        }.show()
}

private fun Activity.openInYouTube(song: Found) {
    val link = Uri.parse("https://music.youtube.com/search?q=" + Uri.encode(song.words))
    try { startActivity(Intent(Intent.ACTION_VIEW, link)) }
    catch (_: Exception) { Toast.makeText(this, "No app can open that", Toast.LENGTH_SHORT).show() }
}

// found videos are remembered while the app is open, to save searches
private val videos = mutableMapOf<String, String>()

private fun Activity.play(list: List<Found>, start: Int, pause: () -> Unit) {
    if (start < 0) return
    if (store().getString("ytKey", "").isNullOrEmpty()) {
        AlertDialog.Builder(this).setTitle(list[start].title)
            .setMessage("To play full songs inside the app, add a free YouTube key.")
            .setPositiveButton("Add key") { _, _ -> askKey { if (!store().getString("ytKey", "").isNullOrEmpty()) play(list, start, pause) } }
            .setNegativeButton("Open YouTube Music") { _, _ -> openInYouTube(list[start]) }
            .show()
        return
    }
    pause()
    val (dialog, box) = page()
    var at = start
    val title = words("", 20f).apply { typeface = Typeface.DEFAULT_BOLD }
    val artist = words("", 14f, Color.LTGRAY)
    val status = words("", 14f, Color.GRAY)
    val web = WebView(this).apply {
        setBackgroundColor(Color.BLACK)
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.mediaPlaybackRequiresUserGesture = false
        webChromeClient = WebChromeClient()
    }

    fun load() {
        val song = list[at]
        val mine = at
        title.text = song.title
        artist.text = song.artist
        status.text = "Finding it…"
        web.loadUrl("about:blank")
        val key = store().getString("ytKey", "")!!
        thread {
            var problem = ""
            val video = videos[song.id] ?: try {
                val reply = json("https://www.googleapis.com/youtube/v3/search?part=snippet&type=video&videoEmbeddable=true" +
                    "&maxResults=1&q=" + Uri.encode(song.words) + "&key=" + Uri.encode(key))
                problem = reply.optJSONObject("error")?.optString("message") ?: ""
                reply.items("items").firstOrNull()?.getJSONObject("id")?.getString("videoId")
            } catch (_: Exception) { problem = "Couldn't connect"; null }
            runOnUiThread {
                if (mine != at || !dialog.isShowing) return@runOnUiThread
                if (video == null) {
                    status.text = if (problem.isEmpty()) "Not found on YouTube" else "YouTube said: ${problem.take(160)}"
                    return@runOnUiThread
                }
                videos[song.id] = video
                status.text = ""
                // YouTube requires the app to say who it is, as the page's address
                val app = "https://$packageName"
                web.loadDataWithBaseURL(app, "<body style='margin:0;background:#000'><iframe width='100%' height='100%' " +
                    "src='https://www.youtube.com/embed/$video?autoplay=1&playsinline=1&origin=$app' frameborder='0' " +
                    "allow='autoplay; encrypted-media'></iframe></body>", "text/html", "utf-8", null)
            }
        }
    }

    box.addView(words("⌄", 30f) { dialog.dismiss() })
    // YouTube's player must be at least 200 by 200, with nothing on top of it
    val wide = resources.displayMetrics.widthPixels - px(28)
    box.addView(web, LinearLayout.LayoutParams(-1, maxOf(px(220), wide * 9 / 16)))
    box.addView(title)
    box.addView(artist)
    box.addView(status)
    val buttons = LinearLayout(this)
    fun button(name: String, onTap: () -> Unit) =
        buttons.addView(words(name, 16f, accent(), onTap).apply { gravity = Gravity.CENTER; setPadding(0, px(16), 0, px(16)) },
            LinearLayout.LayoutParams(0, -2, 1f))
    button("◀ Previous") { if (at > 0) { at--; load() } }
    button("YouTube Music") { openInYouTube(list[at]); dialog.dismiss() }
    button("Next ▶") { if (at < list.size - 1) { at++; load() } }
    box.addView(buttons)
    dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    dialog.setOnDismissListener { video = null; web.loadUrl("about:blank"); web.destroy() }
    video = dialog
    dialog.show()
    load()
}

private var video: Dialog? = null

/** The video may only play while you can see it. */
fun closeVideo() {
    video?.dismiss()
}
