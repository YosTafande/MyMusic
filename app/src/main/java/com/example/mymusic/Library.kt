package com.example.mymusic

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.media3.common.Player
import android.provider.OpenableColumns
import org.json.JSONArray
import org.json.JSONObject
import java.net.URL

/** Songs and listening stats, saved as JSON inside the app. */
object Library {
    private fun prefs(c: Context) = c.getSharedPreferences("library", 0)

    private var rawSongs: String? = null
    private var parsed = listOf<JSONObject>()

    /** Reading the saved text is the slow part, so it is only done again after a change. */
    @Synchronized private fun stored(c: Context): List<JSONObject> {
        val raw = prefs(c).getString("songs", "[]")!!
        if (raw !== rawSongs) {
            val a = JSONArray(raw)
            parsed = List(a.length()) { a.getJSONObject(it) }
            rawSongs = raw
        }
        return parsed
    }

    // callers change what they're given, so they get copies
    private fun copy(o: JSONObject) = JSONObject(o, o.keys().asSequence().toList().toTypedArray())

    @Synchronized fun songs(c: Context): MutableList<JSONObject> = stored(c).mapTo(mutableListOf()) { copy(it) }

    @Synchronized fun song(c: Context, uri: String): JSONObject? =
        stored(c).find { it.getString("uri") == uri }?.let { copy(it) }

    @Synchronized fun save(c: Context, song: JSONObject) {
        val all = songs(c)
        val i = all.indexOfFirst { it.getString("uri") == song.getString("uri") }
        if (i < 0) all.add(song) else all[i] = song
        prefs(c).edit().putString("songs", JSONArray(all).toString()).apply()
    }

    /** Leaving early is a skip, hearing most of it is a play, anything between says little. */
    fun judge(c: Context, uri: String, ms: Long): String {
        val length = (songs(c).find { it.getString("uri") == uri }?.optInt("seconds") ?: 0) * 1000L
        return when {
            length == 0L -> if (ms < 30_000) "skips" else "plays"
            ms < minOf(30_000L, length * 3 / 10) -> "skips"
            ms >= length / 2 -> "plays"
            else -> "partial"
        }
    }

    private var lastFinished = ""
    private fun hourKey() = "h" + java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY) / 6
    private fun after(c: Context) = JSONObject(prefs(c).getString("after", "{}")!!)

    /** Remembers which song you finished after which. */
    private fun learnOrder(c: Context, uri: String) {
        if (lastFinished.isNotEmpty() && lastFinished != uri) {
            val all = after(c)
            val next = all.optJSONObject(lastFinished) ?: JSONObject()
            all.put(lastFinished, next.put(uri, next.optInt(uri) + 1))
            prefs(c).edit().putString("after", all.toString()).apply()
        }
        lastFinished = uri
    }

    @Synchronized fun count(c: Context, uri: String, key: String) {
        val s = songs(c).find { it.getString("uri") == uri } ?: return
        if (key == "partial") {
            val inMood = "partial_${mood(c)}"
            save(c, s.put("partial", s.optInt("partial") + 1).put(inMood, s.optInt(inMood) + 1)
                .put("last", System.currentTimeMillis()))
            return
        }
        val time = "${key}_${hourKey()}"
        s.put(time, s.optInt(time) + 1)
        if (key == "plays") {
            learnOrder(c, uri)
            // finishing a song slowly forgives old skips
            val old = "skips_${mood(c)}"
            if (s.optInt(old) > 0) s.put(old, s.optInt(old) - 1)
            val log = JSONArray(prefs(c).getString("log", "[]"))
            val cutoff = System.currentTimeMillis() - 14 * 86_400_000L
            val kept = (0 until log.length()).map { log.getJSONObject(it) }.filter { it.getLong("t") > cutoff }
            val entry = JSONObject().put("t", System.currentTimeMillis()).put("uri", uri)
            prefs(c).edit().putString("log", JSONArray(kept + entry).toString()).apply()
        }
        session.add(Triple(System.currentTimeMillis(), s.optString("genre"), if (key == "plays") 1 else -1))
        val k = "${key}_${mood(c)}"
        save(c, s.put(key, s.optInt(key) + 1).put(k, s.optInt(k) + 1).put("last", System.currentTimeMillis()))
    }

    val moods = arrayOf("Auto", "Car", "Chill", "Workout", "Focus")
    fun mood(c: Context) = prefs(c).getString("mood", "Auto")!!.replace("Anytime", "Auto")

    /** What you finished (+1) or skipped (-1) lately. Kept in memory only, so it fades fast. */
    private val session = mutableListOf<Triple<Long, String, Int>>()

    private fun sessionScore(genre: String): Double {
        val since = System.currentTimeMillis() - 30 * 60_000
        session.removeAll { it.first < since }
        return session.takeLast(10).filter { genre.isNotEmpty() && family(it.second) == family(genre) }
            .sumOf { it.third } * 1.5
    }

    private fun moodFits(mood: String, genre: String) = family(genre) in when (mood) {
        "Workout" -> listOf("hiphop", "electronic", "rock")
        "Chill" -> listOf("calm", "pop")
        "Focus" -> listOf("calm", "electronic")
        else -> emptyList()
    }
    fun setMood(c: Context, mood: String) = prefs(c).edit().putString("mood", mood).apply()

    fun smart(c: Context) = prefs(c).getBoolean("smart", false)
    fun setSmart(c: Context, on: Boolean) = prefs(c).edit().putBoolean("smart", on).apply()

    fun playlists(c: Context) = JSONObject(prefs(c).getString("playlists", "{}")!!)
    fun savePlaylists(c: Context, p: JSONObject) = prefs(c).edit().putString("playlists", p.toString()).apply()
    fun playlist(c: Context, name: String): List<JSONObject> {
        val a = playlists(c).optJSONArray(name) ?: return emptyList()
        val byUri = songs(c).associateBy { it.getString("uri") }
        return (0 until a.length()).mapNotNull { byUri[a.getString(it)] }
    }
    fun toggleInPlaylist(c: Context, name: String, uri: String) {
        val p = playlists(c)
        val a = p.optJSONArray(name) ?: JSONArray()
        val uris = MutableList(a.length()) { a.getString(it) }
        if (!uris.remove(uri)) uris.add(uri)
        savePlaylists(c, p.put(name, JSONArray(uris)))
    }

    /** Uses the picture stored inside the file, if it has one. */
    fun embeddedArt(c: Context, song: JSONObject) {
        val m = MediaMetadataRetriever()
        try {
            m.setDataSource(c, Uri.parse(song.getString("uri")))
            val bytes = m.embeddedPicture ?: return
            val f = java.io.File(c.filesDir, "art${song.getString("uri").hashCode()}")
            f.writeBytes(bytes)
            song.put("art", Uri.fromFile(f).toString())
        } catch (_: Exception) {
        } finally { m.release() }
    }

    private fun removeFile(art: String) {
        if (art.startsWith("file:")) java.io.File(Uri.parse(art).path!!).delete()
    }

    /** Downloads the cover once and keeps it on the phone. Call off the main thread. */
    fun keepArt(c: Context, song: JSONObject, old: String) {
        betterGenre(c, song)
        if (song.optString("art").isEmpty()) deezerCover(song)
        val art = song.optString("art")
        if (art.startsWith("http")) try {
            val f = java.io.File(c.filesDir, "art${song.getString("uri").hashCode()}_${System.currentTimeMillis()}")
            f.writeBytes(URL(art).readBytes())
            song.put("art", Uri.fromFile(f).toString())
        } catch (_: Exception) { }
        if (old != song.optString("art")) removeFile(old)
    }

    /** Saves a picture you chose as the song's cover, shrunk to a sensible size. */
    fun setCover(c: Context, uri: String, picture: Uri): Boolean = try {
        fun open() = c.contentResolver.openInputStream(picture)!!
        val size = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open().use { android.graphics.BitmapFactory.decodeStream(it, null, size) }
        val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = maxOf(1, maxOf(size.outWidth, size.outHeight) / 800) }
        val bitmap = open().use { android.graphics.BitmapFactory.decodeStream(it, null, opts) }!!
        val f = java.io.File(c.filesDir, "art${uri.hashCode()}_${System.currentTimeMillis()}")
        f.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it) }
        songs(c).find { it.getString("uri") == uri }?.let {
            removeFile(it.optString("art"))
            save(c, it.put("art", Uri.fromFile(f).toString()))
        }
        true
    } catch (_: Exception) { false }


    /** Replaces a vague genre with a tag from MusicBrainz or Deezer. Genres you typed yourself are kept. Call off the main thread. */
    fun betterGenre(c: Context, song: JSONObject): Boolean {
        if (song.optString("genre").lowercase() !in listOf("", "arabic", "worldwide", "world", "music")) return false
        val known = listOf("mahraganat", "shaabi", "tarab", "rap", "hip hop", "hip-hop", "trap", "pop", "rock", "metal",
            "electronic", "dance", "house", "r&b", "soul", "jazz", "classical", "indie", "folk", "acoustic")
        val name = song.optString("artist").substringBefore(" - ")
        val artist = Uri.encode(name)
        val title = Uri.encode(song.optString("title"))
        fun json(url: String) = JSONObject(URL(url).openConnection().apply {
            setRequestProperty("User-Agent", "MyMusic/1.0 (personal app)")
            connectTimeout = 8000; readTimeout = 8000
        }.getInputStream().use { it.readBytes().decodeToString() })
        fun names(a: JSONArray) = List(a.length()) { a.getJSONObject(it).getString("name") }
        val sources = listOf<() -> List<String>>(
            {
                val found = json("https://musicbrainz.org/ws/2/artist?fmt=json&limit=1&query=$artist")
                    .getJSONArray("artists").getJSONObject(0)
                if (found.optInt("score") < 90) emptyList() else names(found.getJSONArray("tags"))
            },
            {
                val album = json("https://api.deezer.com/search?limit=1&q=$artist%20$title")
                    .getJSONArray("data").getJSONObject(0).getJSONObject("album").getLong("id")
                names(json("https://api.deezer.com/album/$album").getJSONObject("genres").getJSONArray("data"))
            })
        for (source in sources) try {
            for (tag in source().map { it.lowercase() }) {
                if (known.any { Regex("""(^|[ /-])${Regex.escape(it)}($|[ /-])""").containsMatchIn(tag) }) {
                    song.put("genre", tag.split(" ").joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } })
                    return true
                }
            }
        } catch (_: Exception) { }
        return false
    }

    /** Fills blank genres for ranking only: from the same artist, else from songs you play around it. */
    private fun guessGenres(c: Context, all: List<JSONObject>) {
        val byUri = all.associateBy { it.getString("uri") }
        val log = JSONArray(prefs(c).getString("log", "[]"))
        val order = (0 until log.length()).map { log.getJSONObject(it).getString("uri") }
        fun common(list: List<String>) =
            list.filter { it.isNotEmpty() }.groupingBy { it }.eachCount().entries.maxByOrNull { it.value }?.key
        for (s in all.filter { it.optString("genre").isEmpty() }) {
            val artist = s.optString("artist")
            val sameArtist = all.filter { artist.isNotEmpty() && it.optString("artist") == artist }
            val near = order.indices.filter { order[it] == s.getString("uri") }
                .flatMap { listOfNotNull(order.getOrNull(it - 1), order.getOrNull(it + 1)) }.mapNotNull { byUri[it] }
            (common(sameArtist.map { it.optString("genre") }) ?: common(near.map { it.optString("genre") }))
                ?.let { s.put("genre", it) }
        }
    }

    /** Backup cover source, no key needed. Only accepts a result with a matching title. */
    private fun deezerCover(song: JSONObject) {
        try {
            val title = song.optString("title").trim()
            val found = JSONObject(URL("https://api.deezer.com/search?limit=5&q=" +
                Uri.encode(song.optString("artist") + " " + title)).readText()).getJSONArray("data")
            for (i in 0 until found.length()) {
                val t = found.getJSONObject(i)
                if (t.optString("title").equals(title, ignoreCase = true)) {
                    song.put("art", t.getJSONObject("album").getString("cover_xl"))
                    return
                }
            }
        } catch (_: Exception) { }
    }

    @Volatile private var retrying = false

    /** Looks again for missing lyrics and covers: a few songs at a time, each at most every 3 days. */
    fun retryMissing(c: Context) {
        if (retrying) return
        retrying = true
        try {
            val due = songs(c).filter {
                (it.optString("lyrics").isEmpty() || it.optString("art").isEmpty()) &&
                    System.currentTimeMillis() - it.optLong("tried") > 3 * 86_400_000L
            }.take(5)
            for (song in due) {
                val found = JSONObject(song.toString())
                if (found.optString("lyrics").isEmpty()) lyrics(found)
                if (found.optString("art").isEmpty()) keepArt(c, found, "")
                // reload, so anything changed meanwhile is kept and deleted songs stay deleted
                val now = songs(c).find { it.getString("uri") == song.getString("uri") } ?: continue
                for (key in listOf("lyrics", "synced", "art"))
                    if (now.optString(key).isEmpty() && found.optString(key).isNotEmpty()) now.put(key, found.getString(key))
                save(c, now.put("tried", System.currentTimeMillis()))
            }
        } catch (_: Exception) {
        } finally { retrying = false }
    }

    fun removed(c: Context): Set<String> = prefs(c).getStringSet("removed", emptySet())!!

    /** Removes the song from the app and its playlists, with its saved cover. */
    @Synchronized fun delete(c: Context, uri: String) {
        prefs(c).edit().putStringSet("removed", removed(c) + uri).apply()
        val all = songs(c)
        all.find { it.getString("uri") == uri }?.let { java.io.File(it.optString("local")).delete(); removeFile(it.optString("art")) }
        all.removeAll { it.getString("uri") == uri }
        prefs(c).edit().putString("songs", JSONArray(all).toString()).apply()
        val p = playlists(c)
        for (name in p.keys().asSequence().toList()) {
            val a = p.getJSONArray(name)
            p.put(name, JSONArray(List(a.length()) { a.getString(it) }.filter { it != uri }))
        }
        savePlaylists(c, p)
    }

    /** The timed lyric line at this position, or "" if there is none. */
    fun line(synced: String, ms: Long): String {
        var current = ""
        for (row in synced.lineSequence()) {
            val m = Regex("""\[(\d+):(\d+(?:\.\d+)?)](.*)""").find(row) ?: continue
            val (min, sec, words) = m.destructured
            if (min.toInt() * 60000 + (sec.toDouble() * 1000).toLong() > ms) break
            current = words.trim()
        }
        return current
    }

    /** Strips the junk that downloaders and video titles add. */
    fun tidy(text: String) = text
        .replace(Regex("""(?i)\b(y2mate|ssyoutube|snaptube|tubidy|mp3juice|savefrom)(\.(com|net|cc))?\b|\bwww\.\S+"""), " ")
        .replace(Regex("""(?i)\bofficial\s+(music\s+)?(video|audio)\b|\blyrics?\s+video\b|-\s*topic\b"""), " ")
        .replace(Regex("الكليب الرسمي|فيديو كليب|حصريا|حصرياً"), " ")
        .replace(Regex("""[(\[]\s*[)\]]"""), " ")
        .replace(Regex("""\s+"""), " ")
        .trim(' ', '-', '|')

    fun clean(name: String) = name.substringBeforeLast('.')
        .replace('_', ' ')
        .replace(Regex("""[(\[][^)\]]*(official|video|audio|lyric|HD|4K|\d+kbps)[^)\]]*[)\]]""", RegexOption.IGNORE_CASE), "")
        .replace(Regex("""^\d{1,3}\s*[.\-]\s*"""), "")
        .trim().let(::tidy)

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
        val song = JSONObject().put("uri", uri.toString()).put("title", name)
            .put("artist", artist ?: "").put("genre", genre ?: "")
            .put("query", tidy(listOfNotNull(artist, name).joinToString(" ")))
        val length = MediaMetadataRetriever()
        try {
            length.setDataSource(c, uri)
            song.put("seconds", (length.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0L) / 1000)
        } catch (_: Exception) {
        } finally { length.release() }
        embeddedArt(c, song)
        return song
    }

    /** Looks up details on iTunes and lyrics on LRCLIB. Call off the main thread. */
    /** How a word sounds, without vowels, so Arabic and English spellings can meet. */
    fun sound(word: String): String {
        val arabic = mapOf('ب' to "b", 'ت' to "t", 'ث' to "t", 'ج' to "g", 'ح' to "h", 'خ' to "kh", 'د' to "d", 'ذ' to "z",
            'ر' to "r", 'ز' to "z", 'س' to "s", 'ش' to "sh", 'ص' to "s", 'ض' to "d", 'ط' to "t", 'ظ' to "z", 'غ' to "gh",
            'ف' to "f", 'ق' to "k", 'ك' to "k", 'ل' to "l", 'م' to "m", 'ن' to "n", 'ه' to "h")
        val latin = word.lowercase().map { arabic[it] ?: it.toString() }.joinToString("")
            .replace("ph", "f").replace("th", "t").replace("dh", "d").replace("7", "h").replace("5", "kh")
            .replace('j', 'g').replace('q', 'k').replace('c', 'k')
        return latin.filter { it in "bdfghklmnprstvxz" }.replace(Regex("(.)\\1+"), "$1")
    }

    /** True when every typed word sounds like part of the text, whichever alphabet each uses. */
    fun soundsLike(text: String, typed: String): Boolean {
        val have = text.split(" ").map(::sound)
        val want = typed.trim().split(" ").map(::sound)
        if (want.all { w -> w.length >= 2 && have.any { it.startsWith(w) } }) return true
        // forgive one typo in longer words
        val words = text.lowercase().split(" ")
        return typed.lowercase().trim().split(" ").all { t ->
            words.any { it.startsWith(t) || (t.length >= 4 && oneTypo(it, t)) }
        }
    }

    private fun oneTypo(a: String, b: String): Boolean {
        if (Math.abs(a.length - b.length) > 1) return false
        var i = 0
        while (i < minOf(a.length, b.length) && a[i] == b[i]) i++
        // a wrong, missing, extra or swapped letter
        return a.drop(i + 1) == b.drop(i + 1) || a.drop(i + 1) == b.drop(i) || a.drop(i) == b.drop(i + 1) ||
            (i + 1 < minOf(a.length, b.length) && a[i] == b[i + 1] && a[i + 1] == b[i] && a.drop(i + 2) == b.drop(i + 2))
    }

    private fun words(s: String) = s.lowercase().split(Regex("""[^\p{L}\p{M}\p{N}]+"""))
        .filter { it.length > 1 && it !in listOf("official", "video", "audio", "lyrics", "feat", "ft", "music") }.map { sound(it).ifEmpty { it } }.toSet()

    private fun overlap(name: String, query: Set<String>) =
        words(name).let { w -> if (w.isEmpty()) 0.0 else w.count { it in query }.toDouble() / w.size }

    private fun closeLength(t: JSONObject, song: JSONObject) =
        song.optInt("seconds") > 0 && Math.abs(t.optLong("trackTimeMillis") / 1000 - song.optInt("seconds")) <= 3

    private fun score(t: JSONObject, song: JSONObject): Double {
        val q = words(searchText(song))
        return 3 * overlap(t.optString("trackName"), q) + 2 * overlap(t.optString("artistName"), q) +
            if (closeLength(t, song)) 2 else 0
    }

    private fun searchText(song: JSONObject) =
        song.optString("query").ifBlank { "${song.optString("artist")} ${song.optString("title")}".trim() }

    /** Possible matches, best first. */
    fun candidates(song: JSONObject): List<JSONObject> {
        fun store(term: String, country: String): List<JSONObject> {
            val r = JSONObject(URL("https://itunes.apple.com/search?entity=song&limit=10&country=$country&term=" +
                Uri.encode(term)).readText()).getJSONArray("results")
            return List(r.length()) { r.getJSONObject(it) }
        }
        fun search(term: String) = store(term, "US")
        // the Egyptian store understands more Arabic spellings
        fun egypt(term: String) = store(term, "EG")
        /** Deezer results, reshaped to look like iTunes ones. */
        fun deezer(term: String): List<JSONObject> {
            val link = URL("https://api.deezer.com/search?limit=10&q=" + Uri.encode(term)).openConnection()
            link.setRequestProperty("Accept-Language", "en-US,en")
            val r = JSONObject(link.getInputStream().use { it.readBytes().decodeToString() }).getJSONArray("data")
            return List(r.length()) {
                val t = r.getJSONObject(it)
                val album = t.getJSONObject("album")
                JSONObject().put("trackName", t.getString("title")).put("artistName", t.getJSONObject("artist").getString("name"))
                    .put("collectionName", album.optString("title")).put("artworkUrl100", album.optString("cover_xl"))
                    .put("trackTimeMillis", t.optLong("duration") * 1000).put("source", "Deezer")
            }
        }
        val query = searchText(song)
        val loose = query.replace(Regex("""\(.*?\)|\[.*?]|\||(?i)\b(feat|ft)\b.*"""), " ").replace(" - ", " ").trim()
        // each source may fail or find nothing without affecting the other
        val found = listOf(::search, ::egypt, ::deezer).flatMap { source ->
            try { source(query).ifEmpty { source(loose) } } catch (_: Exception) { emptyList() }
        }
        // prefer English-letter names: borrow them from an iTunes result of the same length
        val arabic = Regex("""[\u0600-\u06FF]""")
        fun isArabic(t: JSONObject) = arabic.containsMatchIn(t.optString("trackName") + t.optString("artistName"))
        val latin = found.filter { !it.has("source") && !isArabic(it) }
        for (t in found.filter { it.has("source") && isArabic(it) }) {
            val twin = latin.find { Math.abs(it.optLong("trackTimeMillis") - t.optLong("trackTimeMillis")) <= 1000 } ?: continue
            t.put("trackName", twin.getString("trackName")).put("artistName", twin.getString("artistName"))
        }
        return found.distinctBy { "${it.optString("trackName")}|${it.optString("artistName")}".lowercase() }
            .sortedByDescending { score(it, song) }
    }

    /** Only accepts a result that resembles the file; otherwise the file's own name is kept. */
    fun match(song: JSONObject) {
        val best = candidates(song).firstOrNull() ?: return
        val titleFits = overlap(best.optString("trackName"), words(searchText(song))) >= 0.6
        if (titleFits || closeLength(best, song)) apply(song, best)
    }

    /** Searches by artist and title, then more loosely. Call off the main thread. */
    fun lyrics(song: JSONObject): Boolean {
        song.remove("lyrics")
        song.remove("synced")
        song.remove("tapped")
        val title = song.optString("title").replace(Regex("""\(.*?\)|\[.*?]"""), "").trim()
        val artist = song.optString("artist")
        val seconds = song.optInt("seconds")
        fun gap(o: JSONObject) = if (seconds == 0) 0.0 else Math.abs(o.optDouble("duration", 0.0) - seconds)
        val searches = listOf(
            "track_name=" + Uri.encode(title) + "&artist_name=" + Uri.encode(artist),
            "q=" + Uri.encode("$artist $title"),
            "q=" + Uri.encode(title))
        for ((n, query) in searches.withIndex()) try {
            val l = JSONArray(URL("https://lrclib.net/api/search?$query").readText())
            val best = List(l.length()) { l.getJSONObject(it) }
                // a title-only search needs the length to agree, or it may be another song
                .filter { !it.isNull("plainLyrics") && (n < 2 || gap(it) <= 4) }
                .minByOrNull { gap(it) + if (it.isNull("syncedLyrics")) 3 else 0 } ?: continue
            song.put("lyrics", best.getString("plainLyrics"))
            if (!best.isNull("syncedLyrics") && gap(best) <= 4) song.put("synced", best.getString("syncedLyrics"))
            return true
        } catch (_: Exception) { }
        try {
            val text = JSONObject(URL("https://api.lyrics.ovh/v1/" + Uri.encode(artist.substringBefore(" - ")) + "/" +
                Uri.encode(title)).readText()).optString("lyrics")
            if (text.isNotBlank()) { song.put("lyrics", text.trim()); return true }
        } catch (_: Exception) { }
        return false
    }

    fun saveLast(c: Context, uri: String, ms: Long) = prefs(c).edit().putString("last", uri).putLong("lastMs", ms).apply()
    fun lastSong(c: Context) = prefs(c).getString("last", "")!! to prefs(c).getLong("lastMs", 0)

    private fun englishArtist(name: String): String {
        if (name.none { it in '\u0600'..'\u06FF' } || name.any { it in 'a'..'z' || it in 'A'..'Z' }) return name
        return try {
            JSONObject(URL("https://itunes.apple.com/search?entity=song&attribute=artistTerm&limit=1&term=" +
                Uri.encode(name)).readText()).getJSONArray("results").getJSONObject(0).getString("artistName")
        } catch (_: Exception) { name }
    }

    fun apply(song: JSONObject, t: JSONObject) {
        try {
            song.put("title", t.getString("trackName")).put("artist", englishArtist(t.getString("artistName")))
                .put("album", t.optString("collectionName")).put("genre", t.optString("primaryGenreName"))
                .put("art", t.optString("artworkUrl100").replace("100x100", "600x600"))
            song.put("alt", t.getString("artistName"))
            lyrics(song)
        } catch (_: Exception) { }
    }

    /**
     * Likes and full listens build your taste. A skip only counts in the mood it happened in,
     * only after repeated skips, and never against a liked song.
     */
    /**
     * 1. Songs heard recently wait until most of the library has had a turn.
     * 2. The rest are ordered by how well they suit this mood, with some surprise.
     * 3. Adored songs and artists are spread out.
     */
    fun recommended(c: Context): List<JSONObject> {
        val all = songs(c)
        val mood = mood(c)
        guessGenres(c, all)
        // how often songs of this artist or genre are finished rather than skipped, from 0 to 1
        fun finished(key: String) = all.groupBy { it.optString(key) }.mapValues { (k, v) ->
            if (k.isEmpty()) 0.5 else (v.sumOf { it.optInt("plays") } + 1.0) /
                (v.sumOf { it.optInt("plays") + it.optInt("skips") } + 2.0)
        }
        val artists = finished("artist")
        val genres = finished("genre")
        val hour = hourKey()
        val score = all.associate {
            val plays = it.optInt("plays_$mood")
            val skips = it.optInt("skips_$mood")
            val partial = it.optInt("partial_$mood")
            val inMood = (plays + 0.5 * partial + 1.0) / (plays + skips + partial + 2.0)
            // a like is a small nudge, stronger in a mood where you've actually played the song
            val liked = if (it.optInt("liked") == 1) (if (plays > 0) 1.2 else 0.5) else 0.0
            val unheard = if (it.optInt("plays") + it.optInt("skips") + it.optInt("partial") == 0) 2.0 else 0.0
            val fits = if (moodFits(mood, it.optString("genre"))) 1.0 else 0.0
            // does it usually get finished at this time of day?
            val atThisHour = (it.optInt("plays_$hour") + 1.0) / (it.optInt("plays_$hour") + it.optInt("skips_$hour") + 2.0)
            it.getString("uri") to (1.5 * atThisHour + 4 * inMood + 1.5 * (artists[it.optString("artist")] ?: 0.5) +
                1.5 * (genres[it.optString("genre")] ?: 0.5) + liked + unheard + fits +
                sessionScore(it.optString("genre")).coerceIn(-3.0, 3.0) * 0.5 + minOf(it.optInt("queued"), 5) * 0.2 +
                Math.random() * 3)
        }
        // the most recently heard 60% of the library rests, oldest of them coming back first
        val resting = resting(all)
        val (waiting, ready) = all.filter { it.optInt("disliked") == 0 }.partition { it.getString("uri") in resting }
        val ordered = ready.sortedByDescending { score[it.getString("uri")] } + waiting.sortedBy { it.optLong("last") }
        return spread(ordered, after(c)) + all.filter { it.optInt("disliked") == 1 }
    }

    private fun resting(all: List<JSONObject>) = all.filter { it.optLong("last") > 0 }
        .sortedByDescending { it.optLong("last") }.take(all.size * 6 / 10).map { it.getString("uri") }.toSet()

    /** At most one adored song in every 8, and no artist twice within 3 songs, where possible. */
    private fun spread(ranked: List<JSONObject>, follows: JSONObject): List<JSONObject> {
        val left = ranked.toMutableList()
        val out = mutableListOf<JSONObject>()
        while (left.isNotEmpty()) {
            val adoredLately = out.takeLast(7).any { it.optInt("adored") == 1 }
            val artists = out.takeLast(2).map { it.optString("artist") }
            fun adoreOk(s: JSONObject) = !adoredLately || s.optInt("adored") == 0
            // only look a little way ahead, so resting songs don't jump the line
            val near = left.take(25)
            val fitting = near.filter { adoreOk(it) && it.optString("artist") !in artists }
            // prefer a song you've tended to finish right after the previous one
            val usual = out.lastOrNull()?.let { follows.optJSONObject(it.getString("uri")) }
            val follower = usual?.let { u -> fitting.maxByOrNull { u.optInt(it.getString("uri")) }
                ?.takeIf { u.optInt(it.getString("uri")) > 0 } }
            var i = near.indexOf(follower ?: fitting.firstOrNull())
            if (i < 0) i = near.indexOfFirst(::adoreOk)
            out.add(left.removeAt(maxOf(i, 0)))
        }
        return out
    }

    fun undrop(uri: String) { dropped.remove(uri) }

    /** Picks you removed from the queue; left alone until the app restarts. */
    private val dropped = mutableSetOf<String>()

    /** Taking a suggestion out of the queue says "not now". */
    fun drop(c: Context, uri: String) {
        dropped.add(uri)
        val genre = songs(c).find { it.getString("uri") == uri }?.optString("genre") ?: ""
        session.add(Triple(System.currentTimeMillis(), genre, -1))
    }

    /** Queueing a song yourself says you like it. */
    @Synchronized fun wanted(c: Context, uris: List<String>) {
        for (song in songs(c)) if (song.getString("uri") in uris) save(c, song.put("queued", song.optInt("queued") + 1))
    }

    private fun singers(song: JSONObject) = song.optString("artist").lowercase().split(",", "&", "،")
        .map { it.trim() }.filter { it.isNotEmpty() }.toSet()

    /** The mood of a song, one letter each, saved on the song as "vibe". */
    val vibes = listOf("R" to "Romantic", "H" to "Happy", "S" to "Sad", "C" to "Calm", "E" to "Intense", "B" to "Breakup")
    fun vibeName(song: JSONObject) = song.optString("vibe").let { saved -> vibes.find { it.first == saved }?.second ?: saved }

    /** Moods you made yourself, saved under their own names. */
    fun ownVibes(c: Context): List<String> {
        val a = JSONArray(prefs(c).getString("vibes", "[]"))
        return List(a.length()) { a.getString(it) }
    }
    fun addVibes(c: Context, names: List<String>) =
        prefs(c).edit().putString("vibes", JSONArray((ownVibes(c) + names).distinct()).toString()).apply()
    private val nearMoods = setOf("BS", "BE", "CS", "CR", "HR", "EH")

    private fun closeness(a: String, b: String) = when {
        a.isEmpty() || b.isEmpty() -> 0.0
        a == b -> 2.0
        listOf(a, b).sorted().joinToString("") in nearMoods -> 1.0
        else -> 0.0
    }

    /** "ar" or "en", judged by the alphabet of the lyrics, or of the names when there are none. */
    private fun language(song: JSONObject): String {
        var arabic = 0
        var latin = 0
        var tag = false
        // text in [brackets] is timing and section names, not lyrics
        for (ch in song.optString("lyrics")) when {
            ch == '[' -> tag = true
            ch == ']' -> tag = false
            tag -> {}
            ch in '\u0600'..'\u06FF' -> arabic++
            ch in 'a'..'z' || ch in 'A'..'Z' -> latin++
        }
        if (arabic + latin > 0) return if (arabic > latin) "ar" else "en"
        val names = song.optString("title") + song.optString("artist")
        return if (names.any { it in '\u0600'..'\u06FF' } || family(song.optString("genre")) == "arabic") "ar" else "en"
    }

    /** A language whose picks you keep skipping, until you choose a song yourself again. */
    private var tired: String? = null
    private var tiredSince: String? = null
    private var lastSkipped = ""

    /** Call for every pick you leave. True when two in a row in one language were skipped. */
    fun skippedPick(c: Context, uri: String, skipped: Boolean): Boolean {
        val language = if (skipped) song(c, uri)?.let { language(it) } ?: "" else ""
        val twice = language.isNotEmpty() && language == lastSkipped
        lastSkipped = if (twice) "" else language
        if (twice) { tired = language; tiredSince = null }
        return twice
    }

    /**
     * What to play after `seed`: your general taste, pulled towards songs that go with it.
     * `anchor` is the last song you chose yourself; only it decides which language leads,
     * so picks can't keep feeding themselves. `queued` is how many picks already follow it.
     */
    fun picks(c: Context, seed: String, anchor: String, queued: Int, skip: Set<String>, count: Int,
              pool: Set<String>? = null): List<JSONObject> {
        val ranked = recommended(c).filter { it.optInt("disliked") == 0 && (pool == null || it.getString("uri") in pool) }
        val all = songs(c)
        val now = all.find { it.getString("uri") == seed }
        val follows = after(c).optJSONObject(seed)
        val resting = resting(all)
        val scored = ranked.mapIndexed { place, song ->
            var score = 4.0 * (ranked.size - place) / ranked.size
            if (now != null) {
                if (singers(song).any { it in singers(now) }) score += 1.5
                val genre = now.optString("genre")
                if (genre.isNotEmpty() && family(song.optString("genre")) == family(genre)) score += 2.0
                score += closeness(now.optString("vibe"), song.optString("vibe"))
            }
            // songs you've often finished right after this one
            score += minOf(follows?.optInt(song.getString("uri")) ?: 0, 3)
            // often skipped counts against a song, unless you hearted it
            if (song.optInt("liked") == 0 && song.optInt("adored") == 0)
                score -= minOf(1.5, 0.75 * maxOf(0, song.optInt("skips") - song.optInt("plays")))
            song to score
        }.filter { it.first.getString("uri") !in skip && it.first.getString("uri") !in dropped }
            .sortedByDescending { it.second }.map { it.first }

        // worked out once, because reading every lyric again for each place is slow
        val languages = all.associate { it.getString("uri") to language(it) }
        fun language(song: JSONObject) = languages[song.getString("uri")]
        val lead = languages[anchor]
        if (tired != null) {
            if (tiredSince == null) tiredSince = anchor
            else if (tiredSince != anchor) tired = null
        }
        val natural = all.count { language(it) == lead }.toDouble() / maxOf(1, all.size)
        // strong right after your choice, then fading back to the usual mix of your library
        fun share(position: Int) = when {
            tired == lead -> minOf(natural, 0.2)
            position < 5 -> maxOf(natural, 0.7)
            position < 10 -> maxOf(natural, 0.5)
            else -> natural
        }

        val left = scored.toMutableList()
        val out = mutableListOf<JSONObject>()
        // picks: no more than two by one artist. A shuffle plays everything, so it only keeps them apart.
        fun roomFor(artist: String) = artist.isEmpty() ||
            if (pool == null) out.count { it.optString("artist") == artist } < 2
            else out.takeLast(2).none { it.optString("artist") == artist }
        fun take(wanted: (JSONObject) -> Boolean): JSONObject? {
            var i = left.indexOfFirst { wanted(it) && roomFor(it.optString("artist")) }
            if (i < 0 && pool != null) i = left.indexOfFirst(wanted)
            return if (i < 0) null else left.removeAt(i)
        }
        fun fresh(song: JSONObject) = song.getString("uri") !in resting

        var due = 0.5
        for (position in 0 until queued + count) {
            due += if (lead == null) 0.0 else share(position)
            val same = due >= 1.0
            if (same) due -= 1.0
            if (position < queued) continue
            val song = if (lead == null) take { true }
                // a song that is still resting is never brought back just to fill a language slot
                else if (same) take { language(it) == lead && fresh(it) } ?: take { language(it) != lead && fresh(it) }
                else take { language(it) != lead && fresh(it) }
            (song ?: take { true })?.let { out.add(it) }
        }
        return out
    }

    /** `first`, then the other songs ordered by the same rules as the picks. */
    fun mix(c: Context, songs: List<JSONObject>, first: JSONObject): List<JSONObject> {
        val uri = first.getString("uri")
        val pool = songs.map { it.getString("uri") }.toSet()
        val rest = picks(c, uri, uri, 0, setOf(uri), pool.size, pool)
        // anything disliked or taken out of the queue goes to the end
        val placed = rest.map { it.getString("uri") }.toSet() + uri
        return listOf(first) + rest + songs.filter { it.getString("uri") !in placed }.shuffled()
    }

    private fun skippingALot() = session.takeLast(6).count { it.third < 0 } >= 3

    /** An adored song that hasn't played this sitting, offered when you keep skipping. */
    fun comfort(c: Context): JSONObject? = if (!skippingALot()) null else songs(c).filter {
        it.optInt("adored") == 1 && System.currentTimeMillis() - it.optLong("last") >= 3 * 3600_000L
    }.randomOrNull()

    /** Groups related genres, so liking one also lifts its neighbours. */
    private fun family(genre: String): String {
        val g = genre.lowercase()
        val groups = mapOf(
            "arabic" to listOf("arab", "egypt", "khaleeji", "mahraganat", "shaabi"),
            "hiphop" to listOf("hip", "rap", "r&b", "soul"),
            "electronic" to listOf("electro", "dance", "house", "techno"),
            "rock" to listOf("rock", "metal", "alternative", "punk"),
            "calm" to listOf("classical", "jazz", "ambient", "acoustic", "instrumental"),
            "pop" to listOf("pop")
        )
        return groups.entries.find { e -> e.value.any { it in g } }?.key ?: g
    }
}

/** Re-ranks the songs after the current one. Your own picks stay first, in your order. */
/** Genres in `avoid` were just skipped, so they move down. */
fun reorderUpcoming(c: Context, p: Player, avoid: Set<String> = emptySet()) {
    val upcoming = p.upcoming()
    if (upcoming.isEmpty()) return
    val ranked = Library.recommended(c)
    val order = ranked.map { it.getString("uri") }
    val genres = ranked.associate { it.getString("uri") to it.optString("genre") }
    fun sorted(part: String) = upcoming.filter { it.by() == part }.sortedBy {
        val genre = genres[it.mediaId] ?: ""
        order.indexOf(it.mediaId) + if (genre.isNotEmpty() && genre in avoid) order.size else 0
    }
    p.replaceMediaItems(p.currentMediaItemIndex + 1, p.mediaItemCount,
        upcoming.filter { it.by() == "you" } + sorted("list") + sorted("auto"))
}
