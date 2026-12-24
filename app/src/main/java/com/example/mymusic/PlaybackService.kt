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
        private val stop = Runnable { running?.pause() }
        fun sleep(minutes: Int) {
            timer.removeCallbacks(stop)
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
        val sessionId = (getSystemService(AUDIO_SERVICE) as android.media.AudioManager).generateAudioSessionId()
        player.audioSessionId = sessionId
        Sound.attach(this, sessionId)
        val handler = android.os.Handler(player.applicationLooper)
        handler.post(object : Runnable {
            override fun run() {
                if (running !== player) return
                val on = getSharedPreferences("library", 0).getBoolean("fade", false)
                val left = player.duration - player.currentPosition
                player.volume = if (on && player.duration > 0)
                    (minOf(player.currentPosition, left) / 3000f).coerceIn(0f, 1f) else 1f
                handler.postDelayed(this, 200)
            }
        })
        player.addListener(object : Player.Listener {
            private var skipsInRow = 0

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
                if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) player.pauseAtEndOfMediaItems = false
            }
            override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
                val id = old.mediaItem?.mediaId ?: return
                if (old.mediaItemIndex == new.mediaItemIndex) return
                val skipped = reason == Player.DISCONTINUITY_REASON_SEEK && old.positionMs < 30000
                skipsInRow = if (skipped) skipsInRow + 1 else 0
                if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION) Library.count(this@PlaybackService, id, "plays")
                else if (reason == Player.DISCONTINUITY_REASON_SEEK)
                    Library.count(this@PlaybackService, id, if (old.positionMs < 30000) "skips" else "plays")
                // two skips in a row: the current order isn't working
                if (skipsInRow >= 2 && Library.smart(this@PlaybackService)) {
                    skipsInRow = 0
                    android.os.Handler(player.applicationLooper).post { reorderUpcoming(this@PlaybackService, player) }
                }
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
