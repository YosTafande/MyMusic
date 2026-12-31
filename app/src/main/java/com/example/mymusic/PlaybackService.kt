package com.example.mymusic

import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.ListenableFuture
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures

/** Keeps music playing in the background with notification and lock screen controls. */
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    private var likes: android.content.SharedPreferences.OnSharedPreferenceChangeListener? = null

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
        CrashReport.watch(this)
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
        // the notification, widget or headset may start this without the app: bring the queue back
        val (saved, at) = restoreQueue(this, Library.songs(this))
        if (at >= 0 && saved.isNotEmpty()) {
            player.setMediaItems(saved, at, Library.lastSong(this).second)
            player.repeatMode = repeatFor(this)
            player.prepare()
        }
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
                // two skipped picks in one language: choose the coming ones again
                if (old.mediaItem?.by() == "auto" && Library.skippedPick(this@PlaybackService, id, verdict == "skips")) handler.post {
                    for (i in player.mediaItemCount - 1 downTo player.currentMediaItemIndex + 1)
                        if (player.getMediaItemAt(i).by() == "auto") player.removeMediaItem(i)
                }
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
        val like = SessionCommand("mymusic.like", android.os.Bundle.EMPTY)
        fun heart() {
            val liked = player.currentMediaItem?.mediaId?.let { Library.song(this, it) }?.optInt("liked") == 1
            session?.setCustomLayout(listOf(CommandButton.Builder(
                if (liked) CommandButton.ICON_HEART_FILLED else CommandButton.ICON_HEART_UNFILLED)
                .setDisplayName(if (liked) "Unlike" else "Like").setSessionCommand(like).build()))
        }
        // tapping the notification opens the app
        val open = android.app.PendingIntent.getActivity(this, 0,
            android.content.Intent(this, MainActivity::class.java), android.app.PendingIntent.FLAG_IMMUTABLE)
        session = MediaSession.Builder(this, player).setSessionActivity(open).setCallback(object : MediaSession.Callback {
            override fun onConnect(s: MediaSession, c: MediaSession.ControllerInfo): MediaSession.ConnectionResult =
                MediaSession.ConnectionResult.AcceptedResultBuilder(s).setAvailableSessionCommands(
                    MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon().add(like).build()).build()

            override fun onCustomCommand(s: MediaSession, c: MediaSession.ControllerInfo, command: SessionCommand,
                                         args: android.os.Bundle): ListenableFuture<SessionResult> {
                val id = player.currentMediaItem?.mediaId
                if (command.customAction == like.customAction && id != null) Library.song(this@PlaybackService, id)?.let {
                    Library.save(this@PlaybackService,
                        it.put("liked", 1 - it.optInt("liked")).put("adored", 0).put("disliked", 0))
                }
                return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }

            override fun onPlaybackResumption(s: MediaSession, c: MediaSession.ControllerInfo):
                    ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
                val (items, from) = restoreQueue(this@PlaybackService, Library.songs(this@PlaybackService))
                return if (from < 0 || items.isEmpty()) Futures.immediateFailedFuture(UnsupportedOperationException())
                else Futures.immediateFuture(MediaSession.MediaItemsWithStartPosition(items, from,
                    Library.lastSong(this@PlaybackService).second))
            }

            override fun onAddMediaItems(s: MediaSession, c: MediaSession.ControllerInfo, items: MutableList<MediaItem>) =
                Futures.immediateFuture(items.map { it.buildUpon().setUri(it.mediaId).build() }.toMutableList())
        }).build()
        // keeps the heart right after a new song, or a like made inside the app
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = heart()
        })
        val watcher = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == "songs") handler.post { if (running === player) heart() }
        }
        likes = watcher
        getSharedPreferences("library", 0).registerOnSharedPreferenceChangeListener(watcher)
        heart()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    /** Swiping the app away keeps the service, so the notification's buttons go on working. */
    override fun onTaskRemoved(rootIntent: android.content.Intent?) {}

    override fun onDestroy() {
        likes?.let { getSharedPreferences("library", 0).unregisterOnSharedPreferenceChangeListener(it) }
        session?.run { player.release(); release() }
        session = null
        running = null
        super.onDestroy()
    }
}
