package com.example.mymusic

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.net.Uri
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URL
import java.security.MessageDigest
import kotlin.concurrent.thread

private fun prefs(c: Context) = c.getSharedPreferences("online", 0)

/** A Navidrome (Subsonic-compatible) server. Only a token is stored, never the password. */
private fun api(c: Context, method: String, extra: String): String {
    val p = prefs(c)
    return "${p.getString("server", "")}/rest/$method?u=${Uri.encode(p.getString("user", ""))}&t=${p.getString("token", "")}" +
        "&s=${p.getString("salt", "")}&v=1.16.1&c=mymusic&f=json&$extra"
}

/** The saved copy of a stream, if it has been downloaded. */
fun offlineCopy(c: Context, stream: String): String? {
    val saved = prefs(c).getString("copy:$stream", null) ?: return null
    return if (File(Uri.parse(saved).path!!).exists()) saved else null
}

fun Activity.openOnline(player: Player?) {
    sheet("Online music", arrayOf("🖥   Search my server", "📻   Internet radio", "⚙   Connect my server")) { i ->
        when (i) {
            0 -> if (prefs(this).getString("server", "")!!.isEmpty()) connect() else ask("Song or artist") { search(it, player) }
            1 -> ask("Station name, genre or country") { radio(it, player) }
            else -> connect()
        }
    }
}

private fun Activity.ask(hint: String, done: (String) -> Unit) {
    val input = EditText(this).apply { this.hint = hint; setSingleLine() }
    AlertDialog.Builder(this).setView(input).setPositiveButton("Search") { _, _ -> done(input.text.toString().trim()) }.show()
}

private fun Activity.connect() {
    fun field(hint: String, value: String) = EditText(this).apply { this.hint = hint; setText(value); setSingleLine() }
    val server = field("Server address, e.g. https://music.example.com", prefs(this).getString("server", "")!!)
    val user = field("Username", prefs(this).getString("user", "")!!)
    val password = field("Password", "").apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }
    val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(48, 24, 48, 0) }
    box.addView(server); box.addView(user); box.addView(password)
    AlertDialog.Builder(this).setTitle("Navidrome server").setView(box).setPositiveButton("Connect") { _, _ ->
        val salt = System.nanoTime().toString(36)
        val token = MessageDigest.getInstance("MD5").digest((password.text.toString() + salt).toByteArray())
            .joinToString("") { "%02x".format(it) }
        prefs(this).edit().putString("server", server.text.toString().trim().trimEnd('/'))
            .putString("user", user.text.toString().trim()).putString("salt", salt).putString("token", token).apply()
        thread {
            val ok = try {
                JSONObject(URL(api(this, "ping", "")).readText()).getJSONObject("subsonic-response").getString("status") == "ok"
            } catch (_: Exception) { false }
            runOnUiThread { Toast.makeText(this, if (ok) "Connected" else "Couldn't connect. Check the address and login.", Toast.LENGTH_LONG).show() }
        }
    }.show()
}

private fun item(uri: String, title: String, artist: String, art: String): MediaItem {
    val meta = MediaMetadata.Builder().setTitle(title).setArtist(artist)
    if (art.isNotEmpty()) meta.setArtworkUri(Uri.parse(art))
    return MediaItem.Builder().setMediaId(uri).setMediaMetadata(meta.build()).build()
}

private fun Activity.fetch(work: () -> Unit) = thread {
    try { work() } catch (_: Exception) {
        runOnUiThread { Toast.makeText(this, "Couldn't reach it. Check your connection.", Toast.LENGTH_LONG).show() }
    }
}

private fun Activity.search(query: String, player: Player?) = fetch {
    val found = JSONObject(URL(api(this, "search3", "songCount=40&artistCount=0&albumCount=0&query=" + Uri.encode(query))).readText())
        .getJSONObject("subsonic-response").getJSONObject("searchResult3").optJSONArray("song") ?: JSONArray()
    val songs = List(found.length()) { found.getJSONObject(it) }
    val streams = songs.map { api(this, "stream", "id=" + Uri.encode(it.getString("id"))) }
    runOnUiThread {
        if (songs.isEmpty()) Toast.makeText(this, "Nothing found", Toast.LENGTH_SHORT).show()
        else sheet("From your server", Array(songs.size) {
            val mark = if (offlineCopy(this, streams[it]) != null) "✅" else "☁"
            "$mark   ${songs[it].getString("title")} · ${songs[it].optString("artist")}"
        }) { i ->
            sheet(songs[i].getString("title"), arrayOf("▶   Play", "⬇   Download")) { action ->
                if (action == 1) download(songs[i], streams[i])
                else player?.let { p ->
                    // downloaded songs play from the phone; the rest stream
                    p.setMediaItems(songs.indices.map { n ->
                        val s = songs[n]
                        item(offlineCopy(this, streams[n]) ?: streams[n], s.getString("title"), s.optString("artist"),
                            api(this, "getCoverArt", "id=" + Uri.encode(s.optString("coverArt"))))
                    }, i, 0L)
                    p.prepare()
                    p.play()
                }
            }
        }
    }
}

private fun Activity.download(s: JSONObject, stream: String) {
    if (offlineCopy(this, stream) != null) {
        Toast.makeText(this, "Already downloaded", Toast.LENGTH_SHORT).show()
        return
    }
    Toast.makeText(this, "Downloading. Keep the app open.", Toast.LENGTH_SHORT).show()
    fetch {
        val folder = File(filesDir, "offline").apply { mkdirs() }
        val part = File(folder, "${stream.hashCode()}.part")
        val connection = URL(stream).openConnection()
        connection.getInputStream().use { input ->
            // a server error arrives as text, not audio
            check(connection.contentType?.startsWith("audio") == true)
            part.outputStream().use { input.copyTo(it) }
        }
        val file = File(folder, "${stream.hashCode()}.audio")
        check(part.renameTo(file))
        val uri = Uri.fromFile(file).toString()
        val song = JSONObject().put("uri", uri).put("title", s.getString("title")).put("artist", s.optString("artist"))
            .put("album", s.optString("album")).put("genre", s.optString("genre")).put("seconds", s.optInt("duration"))
            .put("query", s.optString("artist") + " " + s.getString("title"))
            .put("art", api(this, "getCoverArt", "id=" + Uri.encode(s.optString("coverArt"))))
        Library.keepArt(this, song, "")
        Library.save(this, song)
        prefs(this).edit().putString("copy:$stream", uri).apply()
        runOnUiThread { Toast.makeText(this, "Downloaded to your library", Toast.LENGTH_SHORT).show() }
    }
}

private fun Activity.radio(query: String, player: Player?) = fetch {
    val base = "https://de1.api.radio-browser.info/json/stations/search?limit=40&hidebroken=true&order=votes&reverse=true&"
    fun stations(key: String) = JSONArray(URL(base + key + "=" + Uri.encode(query)).readText())
    var found = stations("name")
    if (found.length() == 0) found = stations("tag")
    if (found.length() == 0) found = stations("country")
    val list = List(found.length()) { found.getJSONObject(it) }
    runOnUiThread {
        if (list.isEmpty()) Toast.makeText(this, "No stations found", Toast.LENGTH_SHORT).show()
        else sheet("Live radio", Array(list.size) { "📻   ${list[it].getString("name").trim()} · ${list[it].optString("country")}" }) { i ->
            player?.let { p ->
                val s = list[i]
                p.setMediaItem(item(s.getString("url_resolved"), s.getString("name").trim(), "Live radio", s.optString("favicon")))
                p.prepare()
                p.play()
            }
        }
    }
}
