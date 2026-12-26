package com.example.mymusic

import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures

/** Keeps music playing in the background with notification and lock screen controls. */
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null

    companion object {
        private val timer = android.os.Handler(android.os.Looper.getMainLooper())
        private var running: ExoPlayer? = null
        var sleeping = false
        private val stop = Runnable { running?.pause(); sleeping = false }
        fun sleep(minutes: Int) {
            timer.removeCallbacks(stop)
            sleeping = minutes != 0
            // -1 means stop when the current song ends
            running?.pauseAtEndOfMediaItems = minutes == -1
            if (minutes > 0) timer.postDelayed(stop, minutes * 60000L)
        }
    }

    override fun onCreate() {
        super.onCreate()
        val player = ExoPlayer.Builder(this)
            .setAudioAttributes(AudioAttributes.DEFAULT, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(androidx.media3.common.C.WAKE_MODE_LOCAL)
            .build()
        running = player
        player.addListener(object : Player.Listener {
            private var retried = ""
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                val id = player.currentMediaItem?.mediaId ?: return
                if (!id.startsWith("mm://")) return
                if (retried != id) { retried = id; player.prepare(); return }
                android.widget.Toast.makeText(this@PlaybackService, "Track unavailable. Is it downloaded?",
                    android.widget.Toast.LENGTH_SHORT).show()
                if (player.hasNextMediaItem()) { player.seekToNextMediaItem(); player.prepare() }
            }
        })
        val sessionId = (getSystemService(AUDIO_SERVICE) as android.media.AudioManager).generateAudioSessionId()
        player.audioSessionId = sessionId
        Sound.attach(this, sessionId)
        val handler = android.os.Handler(player.applicationLooper)
        handler.post(object : Runnable {
            override fun run() {
                if (running !== player) return
                val settings = getSharedPreferences("library", 0)
                player.skipSilenceEnabled = settings.getBoolean("skipSilence", false)
                val on = settings.getBoolean("fade", false)
                val left = player.duration - player.currentPosition
                player.volume = if (on && player.duration > 0)
                    (minOf(player.currentPosition, left) / 3000f).coerceIn(0f, 1f) else 1f
                handler.postDelayed(this, 200)
            }
        })
        val tidy = Runnable {
            if (running === player) {
                topUp(this, player)
                saveQueue(this, player)
            }
        }
        player.addListener(object : Player.Listener {
            private fun later() { handler.removeCallbacks(tidy); handler.post(tidy) }
            override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) = later()
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = later()
            override fun onRepeatModeChanged(repeatMode: Int) = later()
        })
        player.addListener(object : Player.Listener {
            private var skipsInRow = 0
            private val skipped = mutableSetOf<String>()

            private fun remember() {
                val id = player.currentMediaItem?.mediaId ?: return
                Library.saveLast(this@PlaybackService, id, player.currentPosition)
                MusicWidget.draw(this@PlaybackService,
                    player.currentMediaItem?.mediaMetadata?.title?.toString() ?: "My Music", player.isPlaying)
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) = remember()
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = remember()
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                // the timer is used up once it has stopped the music
                if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) player.pauseAtEndOfMediaItems = false.also { sleeping = false }
            }
            override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
                val id = old.mediaItem?.mediaId ?: return
                if (old.mediaItemIndex == new.mediaItemIndex) return
                val automatic = reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION
                if (!automatic && reason != Player.DISCONTINUITY_REASON_SEEK) return
                val verdict = if (automatic) "plays" else Library.judge(this@PlaybackService, id, old.positionMs)
                skipsInRow = if (verdict == "skips") skipsInRow + 1 else 0
                if (skipsInRow == 0) skipped.clear() else skipped.add(id)
                Library.count(this@PlaybackService, id, verdict)
                // a few skips in a row: the current order isn't working
                if (skipsInRow >= 3) {
                            android.os.Handler(player.applicationLooper).post {
                        val genres = Library.songs(this@PlaybackService).filter { it.getString("uri") in skipped }
                            .map { it.optString("genre") }.toSet()
                        reorderUpcoming(this@PlaybackService, player, genres)
                        skipped.clear()
                        android.widget.Toast.makeText(this@PlaybackService, "Queue changed", android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
                if (skipsInRow >= 3) Library.comfort(this@PlaybackService)?.let { song ->
                    val id = song.getString("uri")
                    android.os.Handler(player.applicationLooper).post {
                        for (i in player.mediaItemCount - 1 downTo player.currentMediaItemIndex + 1)
                            if (player.getMediaItemAt(i).mediaId == id) player.removeMediaItem(i)
                        // after anything you queued yourself
                        val mine = player.upcoming().takeWhile { it.by() == "you" }.size
                        if (player.currentMediaItem?.mediaId != id)
                            player.addMediaItem(player.currentMediaItemIndex + 1 + mine, songItem(song, "auto"))
                    }
                }
                if (skipsInRow >= 3) skipsInRow = 0
            }
        })
        session = MediaSession.Builder(this, player).setCallback(object : MediaSession.Callback {
            override fun onAddMediaItems(s: MediaSession, c: MediaSession.ControllerInfo, items: MutableList<MediaItem>) =
                Futures.immediateFuture(items.map { it.buildUpon().setUri(it.mediaId).build() }.toMutableList())
        }).build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    override fun onDestroy() {
        session?.run { player.release(); release() }
        session = null
        running = null
        super.onDestroy()
    }
}
