package com.example.mymusic

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import org.json.JSONArray
import org.json.JSONObject
import java.net.URL

/** Songs and listening stats, saved as JSON inside the app. */
object Library {
    private fun prefs(c: Context) = c.getSharedPreferences("library", 0)

    @Synchronized fun songs(c: Context): MutableList<JSONObject> {
        val a = JSONArray(prefs(c).getString("songs", "[]"))
        return MutableList(a.length()) { a.getJSONObject(it) }
    }

    @Synchronized fun save(c: Context, song: JSONObject) {
        val all = songs(c)
        val i = all.indexOfFirst { it.getString("uri") == song.getString("uri") }
        if (i < 0) all.add(song) else all[i] = song
        prefs(c).edit().putString("songs", JSONArray(all).toString()).apply()
    }

    @Synchronized fun count(c: Context, uri: String, key: String) {
        val s = songs(c).find { it.getString("uri") == uri } ?: return
        val k = "${key}_${mood(c)}"
        save(c, s.put(key, s.optInt(key) + 1).put(k, s.optInt(k) + 1))
    }

    val moods = arrayOf("Anytime", "Car", "Chill", "Workout", "Focus")
    fun mood(c: Context) = prefs(c).getString("mood", "Anytime")!!
    fun setMood(c: Context, mood: String) = prefs(c).edit().putString("mood", mood).apply()

    fun clean(name: String) = name.substringBeforeLast('.')
        .replace('_', ' ')
        .replace(Regex("""[(\[][^)\]]*(official|video|audio|lyric|HD|4K|\d+kbps)[^)\]]*[)\]]""", RegexOption.IGNORE_CASE), "")
        .replace(Regex("""^\d{1,3}\s*[.\-]\s*"""), "")
        .trim()

    /** Reads the file's own tags, falling back to the file name. */
    fun read(c: Context, uri: Uri): JSONObject {
        var file = "Unknown"
        c.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) file = it.getString(0)
        }
        val m = MediaMetadataRetriever()
        var title: String? = null
        var artist: String? = null
        var genre: String? = null
        try {
            m.setDataSource(c, uri)
            title = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
            artist = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
            genre = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_GENRE)
        } catch (_: Exception) {
        } finally { m.release() }
        val name = if (title.isNullOrBlank()) clean(file) else title
        return JSONObject().put("uri", uri.toString()).put("title", name)
            .put("artist", artist ?: "").put("genre", genre ?: "")
            .put("query", listOfNotNull(artist, name).joinToString(" "))
    }

    /** Looks up details on iTunes and lyrics on LRCLIB. Call off the main thread. */
    fun match(song: JSONObject) {
        try {
            val r = JSONObject(URL("https://itunes.apple.com/search?entity=song&limit=1&term=" +
                Uri.encode(song.getString("query"))).readText()).getJSONArray("results")
            if (r.length() == 0) return
            val t = r.getJSONObject(0)
            song.put("title", t.getString("trackName")).put("artist", t.getString("artistName"))
                .put("album", t.optString("collectionName")).put("genre", t.optString("primaryGenreName"))
                .put("art", t.optString("artworkUrl100").replace("100x100", "600x600"))
            song.remove("lyrics")
            val l = JSONArray(URL("https://lrclib.net/api/search?track_name=" + Uri.encode(t.getString("trackName")) +
                "&artist_name=" + Uri.encode(t.getString("artistName"))).readText())
            for (i in 0 until l.length()) {
                val o = l.getJSONObject(i)
                if (!o.isNull("plainLyrics")) { song.put("lyrics", o.getString("plainLyrics")); break }
            }
        } catch (_: Exception) { }
    }

    /**
     * Likes and full listens build your taste. A skip only counts in the mood it happened in,
     * only after repeated skips, and never against a liked song.
     */
    fun recommended(c: Context): List<JSONObject> {
        val all = songs(c)
        val mood = mood(c)
        fun taste(key: String, value: (JSONObject) -> Double) = all.groupBy { it.optString(key) }
            .mapValues { (k, v) -> if (k.isEmpty()) 0.0 else v.sumOf(value) / v.size }
        val overall = { s: JSONObject -> s.optInt("plays") + 3.0 * s.optInt("liked") }
        val artists = taste("artist", overall)
        val genres = taste("genre", overall)
        val moodGenres = taste("genre") { it.optInt("plays_$mood").toDouble() }
        return all.map {
            val plays = it.optInt("plays_$mood")
            val penalty = if (it.optInt("liked") == 1) 0 else maxOf(0, it.optInt("skips_$mood") - plays - 2)
            it to (2 * (artists[it.optString("artist")] ?: 0.0) + (genres[it.optString("genre")] ?: 0.0) +
                2 * (moodGenres[it.optString("genre")] ?: 0.0) + minOf(plays, 5) +
                3 * it.optInt("liked") - penalty + Math.random() * 4)
        }.sortedByDescending { it.second }.map { it.first }
    }
}
