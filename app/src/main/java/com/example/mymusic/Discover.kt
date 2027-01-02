package com.example.mymusic

import android.app.Activity
import android.app.Dialog
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.view.Gravity
import android.view.KeyEvent
import android.view.WindowManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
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
 * Suggestions come from Deezer. Full songs play on YouTube's own site, shown inside the app:
 * nothing is downloaded, and it stops when you leave.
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
    top.addView(words("Done", 15f, accent()) { dialog.dismiss() })
    box.addView(top)
    box.addView(ScrollView(this).apply { addView(rows) }, LinearLayout.LayoutParams(-1, 0, 1f))
    dialog.setOnDismissListener { covers.shutdownNow() }
    dialog.show()
    load()
}

/** YouTube's own site, already searching for the song: tap a video and it plays. */
private fun Activity.play(list: List<Found>, start: Int, pause: () -> Unit) {
    if (start < 0) return
    pause()
    val (dialog, box) = page()
    var at = start
    val title = words("", 15f).apply { maxLines = 1 }
    val web = WebView(this).apply {
        setBackgroundColor(Color.BLACK)
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        webChromeClient = WebChromeClient()
        webViewClient = object : WebViewClient() {
            // stay on web pages: links that try to jump into another app are ignored
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
                request.url.scheme != "https"
        }
    }
    fun load() {
        title.text = "${list[at].title}  ·  ${list[at].artist}"
        web.loadUrl("https://m.youtube.com/results?search_query=" + Uri.encode(list[at].words))
    }

    val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
    top.addView(words("⌄", 30f) { dialog.dismiss() })
    top.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
    box.addView(top)
    box.addView(web, LinearLayout.LayoutParams(-1, 0, 1f))
    val buttons = LinearLayout(this)
    fun button(name: String, onTap: () -> Unit) =
        buttons.addView(words(name, 16f, accent(), onTap).apply { gravity = Gravity.CENTER; setPadding(0, px(14), 0, px(14)) },
            LinearLayout.LayoutParams(0, -2, 1f))
    button("◀ Previous") { if (at > 0) { at--; load() } }
    button("YouTube Music") { openInYouTube(list[at]); dialog.dismiss() }
    button("Next ▶") { if (at < list.size - 1) { at++; load() } }
    box.addView(buttons)
    // the back button goes back a page before it leaves the video
    dialog.setOnKeyListener { _, code, event ->
        if (code == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP && web.canGoBack()) { web.goBack(); true }
        else false
    }
    dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    dialog.setOnDismissListener { video = null; web.loadUrl("about:blank"); web.destroy() }
    video = dialog
    dialog.show()
    load()
}

private fun Activity.openInYouTube(song: Found) {
    val link = Uri.parse("https://music.youtube.com/search?q=" + Uri.encode(song.words))
    try { startActivity(Intent(Intent.ACTION_VIEW, link)) }
    catch (_: Exception) { Toast.makeText(this, "No app can open that", Toast.LENGTH_SHORT).show() }
}

private var video: Dialog? = null

/** The video may only play while you can see it. */
fun closeVideo() {
    video?.dismiss()
}
