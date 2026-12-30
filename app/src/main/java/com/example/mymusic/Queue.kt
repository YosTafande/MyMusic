package com.example.mymusic

import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import org.json.JSONArray
import org.json.JSONObject

/*
 * The queue has three parts, played in this order:
 *   "you"  songs you added yourself
 *   "list" the rest of the list or playlist you started
 *   "auto" songs picked for you, so the music doesn't stop
 * Each queued song carries its part with it.
 */

private const val AHEAD = 5
private const val BATCH = 10

fun MediaItem.by() = mediaMetadata.extras?.getString("by") ?: "list"

fun MediaItem.tagged(by: String): MediaItem = buildUpon()
    .setMediaMetadata(mediaMetadata.buildUpon().setExtras(Bundle().apply { putString("by", by) }).build())
    .build()

fun songItem(s: JSONObject, by: String = "list"): MediaItem {
    val meta = MediaMetadata.Builder().setTitle(s.getString("title")).setArtist(s.optString("artist"))
        .setAlbumTitle(s.optString("album"))
    if (s.optString("art").isNotEmpty()) meta.setArtworkUri(Uri.parse(s.getString("art")))
    return MediaItem.Builder().setMediaId(s.getString("uri")).setUri(s.getString("uri"))
        .setMediaMetadata(meta.build()).build().tagged(by)
}

fun Player.upcoming(): List<MediaItem> =
    if (mediaItemCount == 0) emptyList() else (currentMediaItemIndex + 1 until mediaItemCount).map { getMediaItemAt(it) }

/** Adds your own picks: right now, or after the ones you added before. */
fun Player.enqueue(songs: List<JSONObject>, next: Boolean) {
    val playing = currentMediaItem?.mediaId
    val adding = songs.filter { it.getString("uri") != playing }
    if (adding.isEmpty()) return
    val ids = adding.map { it.getString("uri") }.toSet()
    // a song already coming up moves instead of appearing twice
    for (i in mediaItemCount - 1 downTo currentMediaItemIndex + 1)
        if (i < mediaItemCount && getMediaItemAt(i).mediaId in ids) removeMediaItem(i)
    val at = if (mediaItemCount == 0) 0
        else currentMediaItemIndex + 1 + if (next) 0 else upcoming().takeWhile { it.by() == "you" }.size
    addMediaItems(at, adding.map { songItem(it, "you") })
}

fun autoplay(c: Context) = c.getSharedPreferences("library", 0).getBoolean("autoplay", true)

/** With autoplay the queue grows by itself; without it the list starts over. */
fun repeatFor(c: Context) = if (autoplay(c)) Player.REPEAT_MODE_OFF else Player.REPEAT_MODE_ALL

/** Keeps a few songs ahead, chosen to suit the one playing. */
fun topUp(c: Context, p: Player) {
    if (!autoplay(c) || p.repeatMode != Player.REPEAT_MODE_OFF) return
    val playing = p.currentMediaItem?.mediaId ?: return
    if (p.mediaItemCount - p.currentMediaItemIndex - 1 >= AHEAD) return
    // not what's coming up, and not what was heard a moment ago
    val recent = minOf(20, Library.songs(c).size / 2)
    val skip = (maxOf(0, p.currentMediaItemIndex - recent) until p.mediaItemCount)
        .map { p.getMediaItemAt(it).mediaId }.toSet()
    val items = (0 until p.mediaItemCount).map { p.getMediaItemAt(it) }
    val chosen = items.indexOfLast { it.by() != "auto" }
    val anchor = if (chosen < 0) playing else items[chosen].mediaId
    val picks = Library.picks(c, playing, anchor, items.size - chosen - 1, skip, BATCH)
    if (picks.isNotEmpty()) p.addMediaItems(picks.map { songItem(it, "auto") })
}

fun saveQueue(c: Context, p: Player) {
    if (p.mediaItemCount == 0) return
    val from = maxOf(0, p.currentMediaItemIndex - 30)
    val all = JSONArray()
    for (i in from until minOf(p.mediaItemCount, from + 600)) {
        val item = p.getMediaItemAt(i)
        all.put(JSONObject().put("uri", item.mediaId).put("by", item.by()))
    }
    c.getSharedPreferences("queue", 0).edit().putString("items", all.toString()).apply()
}

/** The queue as you left it and where to start in it, or the whole library if there isn't one. */
fun restoreQueue(c: Context, library: List<JSONObject>): Pair<List<MediaItem>, Int> {
    val last = Library.lastSong(c).first
    val songs = library.associateBy { it.getString("uri") }
    val saved = JSONArray(c.getSharedPreferences("queue", 0).getString("items", "[]"))
    val items = (0 until saved.length()).mapNotNull { i ->
        val entry = saved.getJSONObject(i)
        songs[entry.getString("uri")]?.let { songItem(it, entry.optString("by", "list")) }
    }
    val at = items.indexOfFirst { it.mediaId == last }
    if (at >= 0) return items to at
    return library.map { songItem(it) } to library.indexOfFirst { it.getString("uri") == last }
}
