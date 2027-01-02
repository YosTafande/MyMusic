package com.example.mymusic

import android.app.*
import android.content.*
import android.graphics.*
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.*
import android.text.*
import android.view.*
import android.widget.*
import androidx.media3.common.*
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import org.json.JSONObject
import java.net.URL
import kotlin.concurrent.thread

private var BG = Color.parseColor("#0B0B0F")
private var CARD = Color.parseColor("#1C1C24")
private var GREEN = Color.parseColor("#1DB954")

class MainActivity : Activity() {
    private var player: MediaController? = null
    private var connecting: com.google.common.util.concurrent.ListenableFuture<MediaController>? = null
    private var source = listOf<JSONObject>()
    private var shown = listOf<JSONObject>()
    private var filter = ""
    private var coverFor = ""
    private val covers = object : android.util.LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 8).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val loader = java.util.concurrent.Executors.newFixedThreadPool(3)
    private lateinit var jump: TextView
    private val ticker = Handler(Looper.getMainLooper())
    private lateinit var list: ListView
    private lateinit var header: TextView
    private lateinit var total: TextView
    private var folders: List<String>? = null
    private var openPlaylist: String? = null
    private lateinit var playlistBar: LinearLayout
    private lateinit var selectBar: View
    private lateinit var selectCount: TextView
    private lateinit var removeChip: TextView
    private val selected = linkedSetOf<String>()
    private lateinit var miniArt: ImageView
    private lateinit var miniText: TextView
    private lateinit var miniPlay: ImageView

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun round(color: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(24).toFloat() }

    private fun label(value: String, size: Float, color: Int = Color.WHITE, onTap: (() -> Unit)? = null) =
        TextView(this).apply {
            text = value; textSize = size; setTextColor(color); setPadding(dp(8), dp(6), dp(8), dp(6))
            if (onTap != null) setOnClickListener { onTap() }
        }

    private fun chip(value: String, onTap: () -> Unit) = label(value, 14f, Color.WHITE, onTap).apply {
        background = android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(GREEN), round(CARD), null)
        setPadding(dp(18), dp(10), dp(18), dp(10))
        layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) }
    }

    /** The main action on a screen, filled with the accent colour. */
    private fun main(view: TextView) = view.apply {
        background = round(GREEN); setTextColor(textOn(GREEN)); typeface = Typeface.DEFAULT_BOLD
    }

    private fun tint(alpha: Int) = Color.argb(alpha, Color.red(GREEN), Color.green(GREEN), Color.blue(GREEN))

    private fun cover(view: ImageView, url: String) {
        view.tag = url
        view.setBackgroundColor(CARD)
        view.clipToOutline = true
        view.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, o: Outline) = o.setRoundRect(0, 0, v.width, v.height, dp(10).toFloat())
        }
        val ready = covers[url]
        if (ready != null) view.setImageBitmap(ready) else view.setImageDrawable(icon("note", Color.GRAY))
        if (url.isEmpty() || covers[url] != null || loader.isShutdown) return
        loader.execute {
            // scrolled away before its turn: don't bother
            if (view.tag != url && view !== miniArt) return@execute
            try {
                val bitmap = covers[url] ?: smallCover(url) ?: return@execute
                covers.put(url, bitmap)
                runOnUiThread { if (view.tag == url) view.setImageBitmap(bitmap) }
            } catch (_: Exception) { }
        }
    }

    /** Decodes a cover no bigger than the screen needs. */
    private fun smallCover(url: String): Bitmap? {
        val bytes = URL(url).openStream().use { it.readBytes() }
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, size)
        var step = 1
        while (maxOf(size.outWidth, size.outHeight) / (step * 2) >= 700) step *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = step })
    }

    override fun onDestroy() {
        hideUndo()
        ticker.removeCallbacksAndMessages(null)
        // left connected, it kept updating a screen that no longer exists
        connecting?.let { MediaController.releaseFuture(it) }
        player = null
        loader.shutdownNow()
        super.onDestroy()
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        CrashReport.watch(this)
        CrashReport.offer(this)
        val look = getSharedPreferences("library", 0)
        GREEN = look.getInt("accent", GREEN)
        BG = look.getInt("bg", BG)
        CARD = surface(this)
        // forget the old music server login
        deleteSharedPreferences("online")
        window.statusBarColor = BG
        window.navigationBarColor = BG
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; fitsSystemWindows = true
            setBackgroundColor(BG); setPadding(dp(12), 0, dp(12), 0)
        }
        header = label("Home", 30f).apply { typeface = Typeface.DEFAULT_BOLD }
        root.addView(header)
        total = label("", 13f, Color.GRAY).apply { setPadding(dp(8), 0, 0, dp(8)) }
        val totalRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        totalRow.addView(total, LinearLayout.LayoutParams(0, -2, 1f))
        jump = label("◎ Go to playing", 13f, GREEN) {
            val at = shown.indexOfFirst { it.getString("uri") == player?.currentMediaItem?.mediaId }
            if (at >= 0) list.setSelectionFromTop(at, list.height / 3)
        }.apply { setPadding(dp(8), 0, dp(8), dp(8)); visibility = View.GONE }
        totalRow.addView(jump)
        root.addView(totalRow)
        val searchBox = EditText(this).apply {
            hint = "Search songs, artists or lyrics"; setSingleLine(); setTextColor(Color.WHITE); setHintTextColor(Color.GRAY)
            background = round(CARD); setPadding(dp(16), dp(10), dp(16), dp(10))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) { filter = s.toString(); show(source) }
            })
        }
        root.addView(searchBox)
        val chips = LinearLayout(this).apply { setPadding(0, dp(10), 0, dp(10)) }
        chips.addView(main(chip("▶ Play all") {
            if (folders == null && shown.isNotEmpty()) play(0)
            else Toast.makeText(this, "Open a list of songs first", Toast.LENGTH_SHORT).show()
        }))
        chips.addView(chip("All") { show(library()) })
        lateinit var mood: TextView
        mood = chip("Mood: ${Library.mood(this)}") {
            sheet("Mood", Library.moods) { i ->
                Library.setMood(this, Library.moods[i])
                mood.text = "Mood: ${Library.moods[i]}"
                player?.let { reorderUpcoming(this, it) }
            }
        }
        chips.addView(mood)
        chips.addView(chip("Liked songs") { show(library().filter { it.optInt("liked") == 1 }) })
        chips.addView(chip("Genres") { pickGenre() })
        chips.addView(chip("Sort") { sort() })
        chips.addView(chip("+ Add music") {
            sheet("Add music", arrayOf("🎵   Choose songs", "📁   Add a whole folder")) { i ->
                if (i == 0) pick() else startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), 4)
            }
        })
        chips.addView(chip("Mixes") { mixes() })
        chips.addView(chip("✨ Discover") { discover(current()) { player?.pause() } })
        chips.addView(chip("⚙ Settings") { toolsMenu() })
        val chipBar = HorizontalScrollView(this).apply { addView(chips) }
        root.addView(chipBar)
        playlistBar = LinearLayout(this).apply { setPadding(0, 0, 0, dp(10)) }
        playlistBar.addView(main(chip("▶ Play") {
            if (shown.isEmpty()) openPlaylist?.let { addSongs(it) } else play(0)
        }))
        playlistBar.addView(chip("🔀 Shuffle") {
            if (shown.isEmpty()) openPlaylist?.let { addSongs(it) } else playShuffled(shown)
        })
        playlistBar.addView(chip("+ Add songs") { openPlaylist?.let { addSongs(it) } })
        root.addView(HorizontalScrollView(this).apply { addView(playlistBar) })
        val selectChips = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, 0, 0, dp(10)) }
        selectCount = label("", 15f, GREEN).apply { setPadding(dp(8), 0, dp(12), 0) }
        removeChip = chip("Remove from playlist") { removeSelected() }
        selectChips.addView(selectCount)
        selectChips.addView(chip("+ Playlist") { selectedToPlaylist() })
        selectChips.addView(chip("+ Queue") { selectedToQueue() })
        selectChips.addView(chip("Select all") { selected.addAll(shown.map { it.getString("uri") }); updateSelection() })
        selectChips.addView(removeChip)
        selectChips.addView(chip("✕ Cancel") { clearSelection() })
        selectBar = HorizontalScrollView(this).apply { addView(selectChips); visibility = View.GONE }
        root.addView(selectBar)
        list = ListView(this).apply { divider = null }
        root.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))

        val mini = LinearLayout(this).apply {
            background = round(CARD); gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12), dp(8), dp(12), dp(8))
            setOnClickListener { nowPlaying() }
        }
        // swipe the mini player left or right to change songs
        var miniX = 0f
        mini.setOnTouchListener { v, e ->
            if (e.action == MotionEvent.ACTION_DOWN) miniX = e.rawX
            if (e.action == MotionEvent.ACTION_UP) {
                val moved = e.rawX - miniX
                if (moved < -dp(60)) player?.seekToNextMediaItem()
                else if (moved > dp(60)) player?.seekToPreviousMediaItem()
                else v.performClick()
            }
            true
        }
        miniArt = ImageView(this)
        miniText = label("Nothing playing", 14f).apply { maxLines = 2 }
        miniPlay = ImageView(this).apply { setPadding(dp(10), dp(10), dp(10), dp(10)); setOnClickListener { toggle() } }
        mini.addView(miniArt, dp(44), dp(44))
        mini.addView(miniText, LinearLayout.LayoutParams(0, -2, 1f))
        mini.addView(miniPlay, dp(44), dp(44))
        mini.addView(ImageView(this).apply {
            setImageDrawable(icon("next")); setPadding(dp(10), dp(10), dp(10), dp(10))
            setOnClickListener { player?.seekToNextMediaItem() }
        }, dp(44), dp(44))
        val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000; progressTintList = android.content.res.ColorStateList.valueOf(GREEN)
        }
        root.addView(progress, -1, dp(3))
        root.addView(mini)
        progress.post(object : Runnable {
            override fun run() {
                val p = player
                progress.progress = if (p != null && p.duration > 0) (p.currentPosition * 1000 / p.duration).toInt() else 0
                progress.postDelayed(this, 500)
            }
        })
        val nav = LinearLayout(this)
        val tabs = listOf("Home", "Search", "Library")
        val buttons = mutableListOf<TextView>()
        fun open(tab: String) {
            val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
            header.text = if (tab != "Home") tab else if (hour in 5..11) "Good morning"
                else if (hour in 12..17) "Good afternoon" else "Good evening"
            openPlaylist = null
            clearSelection()
            searchBox.visibility = if (tab == "Search") View.VISIBLE else View.GONE
            chipBar.visibility = if (tab == "Home") View.VISIBLE else View.GONE
            playlistBar.visibility = View.GONE
            searchBox.setText("")
            list.alpha = 0f
            list.animate().alpha(1f).setDuration(180)
            if (tab == "Library") showPlaylists() else show(library())
            buttons.forEachIndexed { i, b ->
                val color = if (tabs[i] == tab) GREEN else Color.GRAY
                b.setTextColor(color)
                val picture = icon(tabs[i].lowercase(), color).apply { setBounds(0, 0, dp(22), dp(22)) }
                b.setCompoundDrawables(null, picture, null, null)
            }
        }
        for (tab in tabs) {
            val b = label(tab, 14f) { open(tab) }.apply { gravity = Gravity.CENTER; setPadding(0, dp(14), 0, dp(14)) }
            val picture = icon(tab.lowercase(), Color.GRAY).apply { setBounds(0, 0, dp(22), dp(22)) }
            b.setCompoundDrawables(null, picture, null, null)
            buttons.add(b)
            nav.addView(b, LinearLayout.LayoutParams(0, -2, 1f))
        }
        root.addView(nav)
        setContentView(root)

        var downX = 0f
        var downY = 0f
        var swiped: View? = null
        var index = -1
        list.setOnTouchListener { view, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.x; downY = e.y; swiped = null
                    index = list.pointToPosition(e.x.toInt(), e.y.toInt())
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.x - downX
                    if (swiped == null && selected.isEmpty() && folders == null && index >= 0 && dx > dp(24) && dx > 2 * Math.abs(e.y - downY)) {
                        swiped = list.getChildAt(index - list.firstVisiblePosition)
                        // stop the list treating this as a tap, hold or scroll
                        val cancel = MotionEvent.obtain(e).apply { action = MotionEvent.ACTION_CANCEL }
                        view.onTouchEvent(cancel); cancel.recycle()
                        view.parent.requestDisallowInterceptTouchEvent(true)
                    }
                    swiped?.let {
                        it.translationX = dx.coerceIn(0f, dp(130).toFloat())
                        it.setBackgroundColor(if (dx > dp(90)) Color.argb(110, Color.red(GREEN), Color.green(GREEN), Color.blue(GREEN)) else CARD)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> swiped?.let {
                    if (e.actionMasked == MotionEvent.ACTION_UP && e.x - downX > dp(90) && index < shown.size) playNext(shown[index])
                    it.animate().translationX(0f).setDuration(180).withEndAction { it.background = null }
                }
            }
            swiped != null
        }
        list.setOnItemClickListener { _, _, i, _ ->
            val names = folders
            if (names == null) { if (selected.isEmpty()) play(i) else pickSong(i) } else if (i == 0) newPlaylist { openList(it); addSongs(it) } else {
                openList(names[i - 1])
                if (shown.isEmpty()) addSongs(names[i - 1])
            }
        }
        list.setOnItemLongClickListener { _, _, i, _ ->
            val names = folders
            if (names == null) pickSong(i) else if (i > 0) playlistMenu(names[i - 1])
            true
        }
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 1)
        val future = MediaController.Builder(this, SessionToken(this, ComponentName(this, PlaybackService::class.java))).buildAsync()
        connecting = future
        future.addListener({
            if (isDestroyed || future.isCancelled) return@addListener
            player = try { future.get() } catch (_: Exception) { return@addListener }
            player?.addListener(object : Player.Listener {
                override fun onEvents(p: Player, events: Player.Events) = refresh()
            })
            resume()
            refresh()
        }, mainExecutor)
        open("Home")
    }

    private fun showQueue() {
        val p = player ?: return
        val dialog = Dialog(this, android.R.style.Theme_Material_NoActionBar)
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; fitsSystemWindows = true
            setBackgroundColor(BG); setPadding(dp(16), dp(8), dp(12), 0)
        }
        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        top.addView(label("Queue", 26f).apply { typeface = Typeface.DEFAULT_BOLD }, LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(chip("Save") {
            val uris = (0 until p.mediaItemCount).map { p.getMediaItemAt(it).mediaId }.distinct()
            newPlaylist { name ->
                val old = Library.playlist(this, name).map { it.getString("uri") }
                Library.savePlaylists(this, Library.playlists(this).put(name, org.json.JSONArray((old + uris).distinct())))
                Toast.makeText(this, "Saved ${uris.size} songs to $name", Toast.LENGTH_SHORT).show()
            }
        })
        top.addView(chip("Done") { dialog.dismiss() })
        page.addView(top)
        lateinit var auto: TextView
        auto = chip("") {
            val on = !autoplay(this)
            getSharedPreferences("library", 0).edit().putBoolean("autoplay", on).apply()
            if (!on) for (i in p.mediaItemCount - 1 downTo p.currentMediaItemIndex + 1)
                if (p.getMediaItemAt(i).by() == "auto") p.removeMediaItem(i)
            // switching the repeat mode is also what wakes the picker up
            p.repeatMode = Player.REPEAT_MODE_ALL
            p.repeatMode = repeatFor(this)
            auto.text = if (on) "∞ Autoplay: on" else "∞ Autoplay: off"
        }
        auto.text = if (autoplay(this)) "∞ Autoplay: on" else "∞ Autoplay: off"
        page.addView(auto, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(8) })
        val rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroller = ScrollView(this).apply { addView(rows) }
        page.addView(scroller, LinearLayout.LayoutParams(-1, 0, 1f))
        val songs = Library.songs(this).associateBy { it.getString("uri") }

        // dragging: the held row follows the finger and the others move out of its way
        val upcoming = mutableListOf<Pair<View, Int>>()
        var dragging: View? = null
        var from = 0
        var to = 0
        var startY = 0f
        var fingerY = 0f
        var startScroll = 0
        var redraw: () -> Unit = {}
        // building every row of a long queue is what made it slow
        var rowsShown = 30

        fun follow() {
            val view = dragging ?: return
            val moved = (fingerY - startY + scroller.scrollY - startScroll)
                .coerceIn((upcoming.first().first.top - view.top).toFloat(), (upcoming.last().first.top - view.top).toFloat())
            view.translationY = moved
            // the slot nearest to where the row is being held
            val target = upcoming.indices.minByOrNull { Math.abs(upcoming[it].first.top - view.top - moved) } ?: from
            if (target == to) return
            to = target
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            upcoming.forEachIndexed { i, pair ->
                if (pair.first !== view) {
                    val shift = if (i > from && i <= to) upcoming[i - 1].first.top - pair.first.top
                        else if (i >= to && i < from) upcoming[i + 1].first.top - pair.first.top else 0
                    pair.first.animate().translationY(shift.toFloat()).setDuration(70)
                }
            }
        }

        // scrolls the list while a row is held near the top or bottom
        val autoScroll = object : Runnable {
            override fun run() {
                if (dragging == null) return
                val corner = IntArray(2)
                scroller.getLocationOnScreen(corner)
                val zone = dp(110).toFloat()
                val above = corner[1] + zone - fingerY
                val below = fingerY - (corner[1] + scroller.height - zone)
                val step = if (above > 0) -(dp(28) * minOf(1f, above / zone)).toInt()
                    else if (below > 0) (dp(28) * minOf(1f, below / zone)).toInt() else 0
                if (step != 0) { scroller.scrollBy(0, step); follow() }
                rows.postDelayed(this, 16)
            }
        }

        fun lift(view: View) {
            val at = upcoming.indexOfFirst { it.first === view }
            if (at < 0 || dragging != null) return
            dragging = view
            from = at; to = at
            startY = fingerY; startScroll = scroller.scrollY
            view.parent.requestDisallowInterceptTouchEvent(true)
            view.background = GradientDrawable().apply { setColor(CARD); cornerRadius = dp(14).toFloat() }
            view.translationZ = dp(8).toFloat()
            view.scaleX = 1.03f; view.scaleY = 1.03f
            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            rows.post(autoScroll)
        }

        fun drop(keep: Boolean) {
            if (dragging == null) return
            dragging = null
            rows.removeCallbacks(autoScroll)
            val old = upcoming.getOrNull(from)?.second ?: return
            val new = upcoming.getOrNull(to)?.second ?: return
            val first = p.currentMediaItemIndex + 1
            if (keep && old != new && old >= first && new >= first && maxOf(old, new) < p.mediaItemCount) {
                // it joins whichever part of the queue you drop it into
                val part = p.getMediaItemAt(new).by()
                p.moveMediaItem(old, new)
                if (p.getMediaItemAt(new).by() != part) p.replaceMediaItem(new, p.getMediaItemAt(new).tagged(part))
            }
            redraw()
        }

        /** The handle lifts its row at once; the rest of the row lifts it after a long press. */
        fun dragTouch(row: View, atOnce: Boolean) = View.OnTouchListener { _, e ->
            fingerY = e.rawY
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { if (atOnce) lift(row); atOnce }
                MotionEvent.ACTION_MOVE -> if (dragging === row) { follow(); true } else atOnce
                MotionEvent.ACTION_UP -> if (dragging === row) { drop(true); true } else atOnce
                MotionEvent.ACTION_CANCEL -> if (dragging === row) { drop(false); true } else atOnce
                else -> atOnce || dragging === row
            }
        }

        fun draw() {
            rows.removeAllViews()
            upcoming.clear()
            val current = p.currentMediaItemIndex
            var part = ""
            val end = minOf(p.mediaItemCount, current + 1 + rowsShown)
            for (at in current until end) {
                if (at == current) rows.addView(label("Now playing", 13f, Color.GRAY))
                else if (p.getMediaItemAt(at).by() != part) {
                    part = p.getMediaItemAt(at).by()
                    val source = getSharedPreferences("library", 0).getString("queueFrom", "your songs")
                    val heading = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(14), 0, dp(4)) }
                    heading.addView(label(when (part) {
                        "you" -> "Your queue"
                        "auto" -> "Picked for you"
                        else -> "Next from $source"
                    }, 15f, GREEN), LinearLayout.LayoutParams(0, -2, 1f))
                    if (part == "you") heading.addView(label("Clear", 14f, Color.LTGRAY) {
                        val gone = mutableListOf<Pair<Int, MediaItem>>()
                        for (i in p.mediaItemCount - 1 downTo p.currentMediaItemIndex + 1)
                            if (p.getMediaItemAt(i).by() == "you") {
                                gone.add((i - p.currentMediaItemIndex) to p.getMediaItemAt(i))
                                p.removeMediaItem(i)
                            }
                        redraw()
                        undo(rows, "Cleared your queue") {
                            for ((offset, item) in gone.reversed())
                                p.addMediaItem(minOf(p.currentMediaItemIndex + offset, p.mediaItemCount), item)
                            redraw()
                        }
                    })
                    rows.addView(heading, -1, -2)
                }
                val song = songs[p.getMediaItemAt(at).mediaId] ?: continue
                val row = LinearLayout(this).apply {
                    gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8), dp(8), 0, dp(8))
                    if (at == current) background = GradientDrawable().apply { setColor(CARD); cornerRadius = dp(14).toFloat() }
                    setOnClickListener { if (doubleTap("queue$at")) {
                        // playing a pick yourself makes it your choice
                        val item = p.getMediaItemAt(at)
                        if (at != p.currentMediaItemIndex && item.by() == "auto") p.replaceMediaItem(at, item.tagged("list"))
                        p.seekTo(at, 0); p.play(); redraw()
                    } }
                }
                val art = ImageView(this)
                cover(art, song.optString("art"))
                row.addView(art, dp(48), dp(48))
                val words = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(4), 0, 0, 0) }
                words.addView(label(song.getString("title"), 15f, if (at == current) GREEN else Color.WHITE).apply {
                    maxLines = 1; ellipsize = TextUtils.TruncateAt.END; setPadding(dp(8), 0, 0, 0) })
                words.addView(label(song.optString("artist"), 12f, Color.GRAY).apply {
                    maxLines = 1; ellipsize = TextUtils.TruncateAt.END; setPadding(dp(8), 0, 0, 0) })
                row.addView(words, LinearLayout.LayoutParams(0, -2, 1f))
                if (at > current) {
                    upcoming.add(row to at)
                    row.setOnLongClickListener { lift(it); true }
                    row.setOnTouchListener(dragTouch(row, false))
                    row.addView(ImageView(this).apply {
                        setImageDrawable(icon("close", Color.GRAY)); setPadding(dp(13), dp(13), dp(13), dp(13))
                        setOnClickListener {
                            val item = p.getMediaItemAt(at)
                            val offset = at - p.currentMediaItemIndex
                            if (item.by() == "auto") Library.drop(this@MainActivity, song.getString("uri"))
                            p.removeMediaItem(at); redraw()
                            undo(rows, "Removed from queue") {
                                Library.undrop(item.mediaId)
                                p.addMediaItem(minOf(p.currentMediaItemIndex + offset, p.mediaItemCount), item)
                                redraw()
                            }
                        }
                    }, dp(42), dp(48))
                    row.addView(ImageView(this).apply {
                        setImageDrawable(icon("drag", Color.LTGRAY)); setPadding(dp(13), dp(13), dp(13), dp(13))
                        setOnTouchListener(dragTouch(row, true))
                    }, dp(50), dp(50))
                }
                rows.addView(row, -1, -2)
            }
            if (end < p.mediaItemCount) rows.addView(label("Show more  (${p.mediaItemCount - end} left)", 15f, GREEN) {
                rowsShown += 30
                redraw()
            }.apply { gravity = Gravity.CENTER; setPadding(0, dp(18), 0, dp(24)) })
        }
        val pending = Runnable { if (dragging == null) draw() }
        redraw = { rows.removeCallbacks(pending); rows.post(pending) }

        // keeps the list right when the song changes while the queue is open
        val watcher = object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = redraw()
            override fun onTimelineChanged(timeline: Timeline, reason: Int) = redraw()
        }
        p.addListener(watcher)
        dialog.setOnDismissListener { hideUndo(); rows.removeCallbacks(autoScroll); rows.removeCallbacks(pending); p.removeListener(watcher) }
        dialog.setContentView(page)
        draw()
        dialog.window?.attributes?.windowAnimations = android.R.style.Animation_InputMethod
        dialog.show()
    }

    private fun webLyrics(song: JSONObject) {
        val words = "${song.optString("artist")} ${song.getString("title")} lyrics كلمات"
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=" + Uri.encode(words))))
            Toast.makeText(this, "Copy the lyrics, then use Edit or search lyrics to paste them", Toast.LENGTH_LONG).show()
        } catch (_: Exception) {
            Toast.makeText(this, "No browser found", Toast.LENGTH_SHORT).show()
        }
    }

    private fun share(song: JSONObject) {
        val send = Intent(Intent.ACTION_SEND).setType("audio/*")
            .putExtra(Intent.EXTRA_STREAM, Uri.parse(song.getString("uri")))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try { startActivity(Intent.createChooser(send, "Share song")) }
        catch (_: Exception) { Toast.makeText(this, "Couldn't share this file", Toast.LENGTH_SHORT).show() }
    }

    /** Every song, in the order you last chose. */
    private fun library(): List<JSONObject> {
        val songs = Library.songs(this)
        return when (getSharedPreferences("library", 0).getInt("sort", 4)) {
            0 -> songs.sortedBy { it.getString("title").lowercase() }
            1 -> songs.sortedBy { it.optString("artist").lowercase() }
            2 -> songs.reversed()
            3 -> songs.sortedByDescending { it.optInt("plays") }
            else -> songs
        }
    }

    private fun sort() {
        val names = listOf("🔤   Title", "🎤   Artist", "🆕   Newest added", "🔥   Most played", "🕰   Oldest added")
        val now = getSharedPreferences("library", 0).getInt("sort", 4)
        sheet("Sort by", names.mapIndexed { i, name -> if (i == now) "$name  ✓" else name }.toTypedArray()) { i ->
            getSharedPreferences("library", 0).edit().putInt("sort", i).apply()
            show(library())
        }
    }

    private fun playNext(song: JSONObject) {
        val p = player ?: return
        if (p.currentMediaItem?.mediaId == song.getString("uri")) {
            Toast.makeText(this, "That one is playing now", Toast.LENGTH_SHORT).show()
            return
        }
        p.enqueue(listOf(song), true)
        p.prepare()
        Library.wanted(this, listOf(song.getString("uri")))
        Toast.makeText(this, "Playing next", Toast.LENGTH_SHORT).show()
    }

    /** Plays this song and carries straight on with picks that suit it. */
    private fun startMix(song: JSONObject) {
        val p = player ?: return
        val uri = song.getString("uri")
        val mine = p.upcoming().filter { it.by() == "you" && it.mediaId != uri }
        val skip = mine.map { it.mediaId }.toSet() + uri
        val picks = Library.picks(this, uri, uri, 0, skip, 10)
        getSharedPreferences("library", 0).edit().putString("queueFrom", "your songs").apply()
        p.shuffleModeEnabled = false
        p.setMediaItems(listOf(songItem(song)) + mine + picks.map { songItem(it, "auto") }, 0, 0)
        p.repeatMode = repeatFor(this)
        p.prepare()
        p.play()
        Toast.makeText(this, if (autoplay(this)) "Mix started" else "Mix started. Turn on Autoplay to keep it going",
            Toast.LENGTH_SHORT).show()
    }

    private fun addToQueue(songs: List<JSONObject>) {
        val p = player ?: return
        p.enqueue(songs, false)
        p.prepare()
        Library.wanted(this, songs.map { it.getString("uri") })
        Toast.makeText(this, if (songs.size == 1) "Added to your queue" else "Added ${songs.size} to your queue",
            Toast.LENGTH_SHORT).show()
    }

    private fun mixes() {
        cards("Mixes", listOf("💎|Forgotten favorites|Loved, not heard lately", "🆕|Never played|Give them a chance",
            "🕘|Recently played|Pick up again", "👯|Duplicates|Find double copies", "📻|Similar|Like this song",
            "🎲|Surprise me|20 good picks")) { i ->
            val all = Library.songs(this)
            val monthAgo = System.currentTimeMillis() - 30 * 86_400_000L
            val picked = when (i) {
                0 -> all.filter { (it.optInt("liked") == 1 || it.optInt("plays") >= 3) && it.optLong("last") < monthAgo }.shuffled()
                1 -> all.filter { it.optInt("plays") + it.optInt("skips") == 0 && it.optLong("last") == 0L }.shuffled()
                2 -> all.filter { it.optLong("last") > 0 }.sortedByDescending { it.optLong("last") }.take(50)
                // same title and artist more than once, listed side by side
                4 -> {
                    val now = current()
                    if (now == null) emptyList() else all.map { song ->
                        song to (if (song.optString("artist") == now.optString("artist")) 2 else 0) +
                            (if (song.optString("genre") == now.optString("genre")) 1 else 0)
                    }.filter { it.second > 0 && it.first.getString("uri") != now.getString("uri") }
                        .sortedByDescending { it.second }.map { it.first }.take(30)
                }
                5 -> Library.recommended(this).filter { it.optInt("disliked") == 0 }.take(60).shuffled().take(20)
                else -> all.groupBy { "${it.getString("title")}|${it.optString("artist")}".lowercase() }
                    .values.filter { it.size > 1 }.flatten()
            }
            if (picked.isEmpty()) Toast.makeText(this, "Nothing here yet", Toast.LENGTH_SHORT).show()
            else show(picked)
        }
    }

    private fun pickGenre() {
        val genres = Library.songs(this).map { it.optString("genre") }.filter { it.isNotEmpty() }
            .groupingBy { it }.eachCount().entries.sortedByDescending { it.value }
        sheet("Genres", genres.map { "🏷   ${it.key} (${it.value})" }.toTypedArray()) { i ->
                show(Library.recommended(this).filter { it.optString("genre") == genres[i].key })
            }
    }

    /** Long press on a playlist. */
    private fun playlistMenu(name: String) {
        sheet(name, arrayOf("▶   Play", "🔀   Shuffle", "➕   Add to queue", "✏   Rename", "🗑   Delete")) { choice ->
            val songs = Library.playlist(this, name)
            when (choice) {
                0 -> startPlaylist(name)
                1 -> if (songs.isNotEmpty()) playShuffled(songs)
                2 -> addToQueue(songs)
                3 -> renamePlaylist(name)
                else -> AlertDialog.Builder(this).setTitle("Delete $name?").setNegativeButton("Cancel", null)
                    .setPositiveButton("Delete") { _, _ ->
                        val before = Library.playlists(this).getJSONArray(name)
                        Library.savePlaylists(this, Library.playlists(this).apply { remove(name) })
                        showPlaylists()
                        undo(list, "Deleted $name") {
                            Library.savePlaylists(this, Library.playlists(this).put(name, before))
                            if (folders != null) showPlaylists()
                        }
                    }.show()
            }
        }
    }

    private fun renamePlaylist(old: String) {
        val input = EditText(this).apply { setText(old); setSingleLine() }
        AlertDialog.Builder(this).setTitle("Rename playlist").setView(input).setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ ->
                val name = input.text.toString().trim()
                val all = Library.playlists(this)
                if (name.isEmpty() || name == old) return@setPositiveButton
                if (all.has(name)) {
                    Toast.makeText(this, "You already have a playlist called $name", Toast.LENGTH_SHORT).show()
                } else {
                    all.put(name, all.getJSONArray(old))
                    all.remove(old)
                    Library.savePlaylists(this, all)
                    showPlaylists()
                }
            }.show()
    }

    private fun pickSong(i: Int) {
        val uri = shown.getOrNull(i)?.getString("uri") ?: return
        if (!selected.remove(uri)) selected.add(uri)
        updateSelection()
    }

    private fun updateSelection() {
        selectBar.visibility = if (selected.isEmpty()) View.GONE else View.VISIBLE
        selectCount.text = "${selected.size} selected"
        removeChip.visibility = if (openPlaylist != null) View.VISIBLE else View.GONE
        (list.adapter as? BaseAdapter)?.notifyDataSetChanged()
    }

    private fun clearSelection() {
        selected.clear()
        updateSelection()
    }

    private fun selectedToQueue() {
        val songs = Library.songs(this).associateBy { it.getString("uri") }
        addToQueue(selected.mapNotNull { songs[it] })
        clearSelection()
    }

    private fun selectedToPlaylist() {
        val uris = selected.toList()
        val names = Library.playlists(this).keys().asSequence().toList()
        val add = { name: String ->
            val old = Library.playlist(this, name).map { it.getString("uri") }
            val all = (old + uris).distinct()
            Library.savePlaylists(this, Library.playlists(this).put(name, org.json.JSONArray(all)))
            val added = all.size - old.size
            Toast.makeText(this, "Added $added to $name", Toast.LENGTH_SHORT).show()
            clearSelection()
            openPlaylist?.let { show(Library.playlist(this, it)) }
        }
        sheet("Add ${uris.size} to…", (names + "+ New playlist").toTypedArray()) { i ->
            if (i < names.size) add(names[i]) else newPlaylist { add(it) }
        }
    }

    private fun removeSelected() {
        val name = openPlaylist ?: return
        val kept = Library.playlist(this, name).map { it.getString("uri") }.filter { it !in selected }
        val before = Library.playlists(this).getJSONArray(name)
        Library.savePlaylists(this, Library.playlists(this).put(name, org.json.JSONArray(kept)))
        clearSelection()
        show(Library.playlist(this, name))
        undo(list, "Removed from $name") {
            Library.savePlaylists(this, Library.playlists(this).put(name, before))
            if (openPlaylist == name) show(Library.playlist(this, name))
        }
    }

    /** Back leaves song selection before it leaves the app. */
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (selected.isNotEmpty()) clearSelection() else super.onBackPressed()
    }

    private fun openList(name: String) {
        clearSelection()
        openPlaylist = name
        header.text = name
        playlistBar.visibility = View.VISIBLE
        show(Library.playlist(this, name))
    }

    private fun addSongs(name: String) {
        val all = Library.songs(this)
        if (all.isEmpty()) {
            Toast.makeText(this, "Add some songs on Home first", Toast.LENGTH_LONG).show()
            return
        }
        val inside = Library.playlist(this, name).map { it.getString("uri") }.toSet()
        val picked = inside.toMutableSet()
        val search = EditText(this).apply { hint = "Search your songs"; setSingleLine() }
        val choices = ListView(this).apply { choiceMode = ListView.CHOICE_MODE_MULTIPLE }
        var visible = all.toList()
        fun fill() {
            val words = search.text.toString().trim()
            visible = all.filter {
                val text = "${it.getString("title")} ${it.optString("artist")} ${it.optString("alt")}"
                text.contains(words, true) || Library.soundsLike(text, words)
            }
            choices.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_multiple_choice,
                visible.map { "${it.getString("title")}\n${it.optString("artist")}" })
            visible.forEachIndexed { i, song -> choices.setItemChecked(i, song.getString("uri") in picked) }
        }
        choices.setOnItemClickListener { _, _, i, _ ->
            val uri = visible[i].getString("uri")
            if (choices.isItemChecked(i)) picked.add(uri) else picked.remove(uri)
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) = fill()
        })
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), 0, dp(16), 0) }
        box.addView(search, -1, -2)
        box.addView(choices, LinearLayout.LayoutParams(-1, resources.displayMetrics.heightPixels * 45 / 100))
        fill()
        AlertDialog.Builder(this).setTitle("Songs in $name").setView(box)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ ->
                for (song in all) {
                    val uri = song.getString("uri")
                    if ((uri in picked) != (uri in inside)) Library.toggleInPlaylist(this, name, uri)
                }
                openList(name)
            }.show()
    }

    private fun showPlaylists() {
        openPlaylist = null
        clearSelection()
        playlistBar.visibility = View.GONE
        header.text = "Library"
        shown = emptyList()
        val names = Library.playlists(this).keys().asSequence().toList()
        folders = names
        showJump()
        list.adapter = object : BaseAdapter() {
            override fun getCount() = names.size + 1
            override fun getItem(i: Int) = i
            override fun getItemId(i: Int) = i.toLong()
            override fun getView(i: Int, old: View?, parent: ViewGroup): View {
                fun boxed() = android.graphics.drawable.InsetDrawable(round(CARD), 0, dp(4), 0, dp(4))
                if (i == 0) return label("+ New playlist", 17f, GREEN).apply {
                    background = boxed(); setPadding(dp(16), dp(20), dp(16), dp(20)) }
                val name = names[i - 1]
                val count = Library.playlist(this@MainActivity, name).size
                val row = LinearLayout(this@MainActivity).apply {
                    gravity = Gravity.CENTER_VERTICAL; background = boxed(); setPadding(dp(8), dp(14), dp(14), dp(14)) }
                row.addView(label("$name\n" + if (count == 1) "1 song" else "$count songs", 16f),
                    LinearLayout.LayoutParams(0, -2, 1f))
                row.addView(ImageView(this@MainActivity).apply {
                    setImageDrawable(icon("play", BG)); setPadding(dp(13), dp(13), dp(13), dp(13))
                    background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(GREEN) }
                    setOnClickListener { startPlaylist(name) }
                }, dp(44), dp(44))
                return row
            }
        }
        total.text = "${names.size} playlists · ${Library.songs(this).size} songs"
    }

    private fun newPlaylist(done: (String) -> Unit) {
        val input = EditText(this).apply { hint = "Playlist name" }
        AlertDialog.Builder(this).setTitle("New playlist").setView(input).setPositiveButton("Create") { _, _ ->
            val name = input.text.toString().trim()
            val all = Library.playlists(this)
            if (name.isNotEmpty()) {
                if (!all.has(name)) Library.savePlaylists(this, all.put(name, org.json.JSONArray()))
                done(name)
            }
        }.show()
    }

    private fun addToPlaylist(uri: String) {
        val names = Library.playlists(this).keys().asSequence().toList()
        val items = (names.map { n ->
            if (Library.playlist(this, n).any { it.getString("uri") == uri }) "Remove from $n" else "Add to $n"
        } + "+ New playlist").toTypedArray()
        sheet("Playlists", items) { i ->
            val done = { name: String ->
                Library.toggleInPlaylist(this, name, uri)
                openPlaylist?.let { show(Library.playlist(this, it)) }
                if (folders != null) showPlaylists()
            }
            if (i < names.size) done(names[i]) else newPlaylist(done)
        }
    }

    private fun delete(uri: String) {
        player?.let { p ->
            for (i in p.mediaItemCount - 1 downTo 0) if (p.getMediaItemAt(i).mediaId == uri) p.removeMediaItem(i)
        }
        Library.delete(this, uri)
        val open = openPlaylist
        if (folders != null) showPlaylists()
        else show(if (open != null) Library.playlist(this, open) else source.filter { it.getString("uri") != uri })
        refresh()
    }

    /** Loads the last song, paused where you stopped. */
    private fun resume() {
        val p = player ?: return
        if (p.mediaItemCount > 0) return
        val all = library()
        val (items, at) = restoreQueue(this, all)
        if (at < 0) return
        queue = all
        p.setMediaItems(items, at, Library.lastSong(this).second)
        p.repeatMode = repeatFor(this)
        p.prepare()
    }

    private var lastTap = ""
    private var lastTapAt = 0L

    /** True on the second tap of the same thing within the system's double-tap time. */
    private fun doubleTap(key: String): Boolean {
        val now = SystemClock.uptimeMillis()
        val second = key == lastTap && now - lastTapAt <= ViewConfiguration.getDoubleTapTimeout()
        lastTap = if (second) "" else key
        lastTapAt = now
        return second
    }

    override fun onStop() {
        closeVideo()
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        kotlin.concurrent.thread { Library.retryMissing(applicationContext) }
        syncFolders { if (folders == null && openPlaylist == null) show(library()) }
        autoBackup()
    }


    private fun toggle() {
        player?.let {
            if (it.isPlaying) it.pause() else {
                // after an error the player has to be made ready again
                if (it.playbackState == Player.STATE_IDLE) it.prepare()
                it.play()
            }
        }
    }

    private fun refresh() {
        val song = current()
        miniText.text = song?.let { "${it.getString("title")}\n${it.optString("artist")}" } ?: "Nothing playing"
        miniPlay.setImageDrawable(icon(if (player?.isPlaying == true) "pause" else "play"))
        (list.adapter as? BaseAdapter)?.notifyDataSetChanged()
        showJump()
        cover(miniArt, song?.optString("art") ?: "")
    }

    private fun showJump() {
        val id = player?.currentMediaItem?.mediaId
        jump.visibility = if (folders == null && shown.any { it.getString("uri") == id }) View.VISIBLE else View.GONE
    }

    private class SongRow(val art: ImageView, val title: TextView, val artist: TextView, val end: TextView)

    private fun show(songs: List<JSONObject>) {
        folders = null
        source = songs
        val before = shown.map { it.getString("uri") }
        shown = songs.filter {
            val text = "${it.getString("title")} ${it.optString("artist")} ${it.optString("lyrics")} ${it.optString("alt")} ${it.optString("query")} ${it.optString("album")}"
            text.contains(filter, true) || Library.soundsLike("${it.getString("title")} ${it.optString("artist")} ${it.optString("alt")}", filter)
        }
        val after = shown.map { it.getString("uri") }
        val minutes = shown.sumOf { it.optInt("seconds") } / 60
        val length = if (minutes >= 60) "  ·  ${minutes / 60} h ${minutes % 60} min" else if (minutes > 0) "  ·  $minutes min" else ""
        total.text = (if (shown.size == 1) "1 song" else "${shown.size} songs") + length
        val kept = before.filter { it in after }
        val sameList = kept.isNotEmpty() && kept.size >= before.size - 1 && after.filter { it in before } == kept
        val scroll = if (sameList) list.onSaveInstanceState() else null
        list.adapter = object : BaseAdapter() {
            override fun getCount() = shown.size
            override fun getItem(i: Int) = shown[i]
            override fun getItemId(i: Int) = i.toLong()
            override fun getView(i: Int, old: View?, parent: ViewGroup): View {
                // rows that scroll off are filled again instead of being rebuilt
                val row = (old as? LinearLayout)?.takeIf { it.tag is SongRow } ?: songRow()
                val views = row.tag as SongRow
                val song = shown[i]
                val uri = song.getString("uri")
                val playing = uri == player?.currentMediaItem?.mediaId
                val picked = uri in selected
                row.translationX = 0f
                row.background = if (picked) round(CARD) else if (playing) round(tint(30)) else null
                cover(views.art, song.optString("art"))
                views.title.text = song.getString("title")
                views.title.setTextColor(if (playing) GREEN else Color.WHITE)
                views.artist.text = song.optString("artist")
                if (selected.isEmpty()) {
                    views.end.text = "⋮"; views.end.setTextColor(Color.LTGRAY)
                    views.end.setOnClickListener { details(song) }
                } else {
                    views.end.text = if (picked) "✓" else "○"
                    views.end.setTextColor(if (picked) GREEN else Color.GRAY)
                    views.end.setOnClickListener(null)
                    views.end.isClickable = false
                }
                return row
            }
        }
        scroll?.let { list.onRestoreInstanceState(it) }
        showJump()
    }

    private fun songRow(): LinearLayout {
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(6), dp(8), 0, dp(8)) }
        val art = ImageView(this)
        val words = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(6), 0, 0, 0) }
        val title = label("", 16f).apply { setPadding(dp(8), 0, 0, 0); maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        val artist = label("", 13f, Color.GRAY).apply { setPadding(dp(8), 0, 0, 0); maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        words.addView(title)
        words.addView(artist)
        val end = label("", 24f).apply { gravity = Gravity.CENTER }
        row.addView(art, dp(52), dp(52))
        row.addView(words, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(end, dp(48), dp(52))
        row.tag = SongRow(art, title, artist, end)
        return row
    }

    /** Player icons drawn on a 24x24 grid, so no image files are needed. */
    private fun icon(name: String, color: Int = Color.WHITE) = object : Drawable() {
        override fun draw(canvas: Canvas) {
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; strokeWidth = 2f }
            canvas.save()
            canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
            canvas.scale(bounds.width() / 24f, bounds.height() / 24f)
            fun shape(vararg v: Float) {
                val path = Path().apply { moveTo(v[0], v[1]); for (i in 2 until v.size step 2) lineTo(v[i], v[i + 1]); close() }
                canvas.drawPath(path, p)
            }
            fun line(a: Float, b: Float, c: Float, d: Float) = canvas.drawLine(a, b, c, d, p)
            fun heart() = Path().apply {
                moveTo(12f, 20f); cubicTo(-4f, 10f, 5f, -1f, 12f, 7f); cubicTo(19f, -1f, 28f, 10f, 12f, 20f); close()
            }
            when (name) {
                "star" -> shape(12f,2f, 15f,9f, 22f,9.5f, 16.5f,14f, 18.5f,21f, 12f,17f, 5.5f,21f, 7.5f,14f, 2f,9.5f, 9f,9f)
                "drag" -> { line(4f, 8f, 20f, 8f); line(4f, 12f, 20f, 12f); line(4f, 16f, 20f, 16f) }
                "up" -> shape(12f, 6f, 20f, 16f, 4f, 16f)
                "down" -> shape(12f, 18f, 4f, 8f, 20f, 8f)
                "close" -> { line(6f, 6f, 18f, 18f); line(18f, 6f, 6f, 18f) }
                "home" -> { shape(3f, 11f, 12f, 3f, 21f, 11f); canvas.drawRect(6f, 11f, 18f, 21f, p) }
                "search" -> { p.style = Paint.Style.STROKE; canvas.drawCircle(10f, 10f, 6f, p); line(14.5f, 14.5f, 20f, 20f) }
                "library" -> { line(5f, 4f, 5f, 20f); line(10f, 4f, 10f, 20f); line(14f, 5f, 20f, 20f) }
                "note" -> { canvas.drawCircle(9.5f, 16f, 2.5f, p); canvas.drawRect(11f, 7f, 12.5f, 16f, p); shape(11f, 7f, 17f, 9f, 17f, 11.5f, 11f, 9.5f) }
                "heart" -> canvas.drawPath(heart(), p)
                "heartline" -> { p.style = Paint.Style.STROKE; canvas.drawPath(heart(), p) }
                "dislike" -> { canvas.drawRect(3f, 4f, 7f, 14f, p); shape(8f, 4f, 18f, 4f, 21f, 14f, 14f, 14f, 14f, 21f, 12f, 21f, 8f, 14f) }
                "lyrics" -> { line(4f, 6f, 20f, 6f); line(4f, 10f, 16f, 10f); line(4f, 14f, 20f, 14f); line(4f, 18f, 13f, 18f) }
                "playlist" -> { line(3f, 6f, 17f, 6f); line(3f, 11f, 17f, 11f); line(3f, 16f, 10f, 16f); line(13f, 17f, 21f, 17f); line(17f, 13f, 17f, 21f) }
                "moon" -> canvas.drawPath(Path().apply {
                    moveTo(14f, 3f); cubicTo(0f, 3f, 1f, 22f, 13f, 21f); cubicTo(17f, 21f, 20f, 18f, 21f, 15f)
                    cubicTo(12f, 18f, 7f, 9f, 14f, 3f); close()
                }, p)
                "more" -> for (x in listOf(5f, 12f, 19f)) canvas.drawCircle(x, 12f, 2f, p)
                "play" -> shape(7f, 4f, 20f, 12f, 7f, 20f)
                "pause" -> { canvas.drawRect(6f, 4f, 10f, 20f, p); canvas.drawRect(14f, 4f, 18f, 20f, p) }
                "next" -> { shape(5f, 5f, 16f, 12f, 5f, 19f); canvas.drawRect(16f, 5f, 19f, 19f, p) }
                "prev" -> { shape(19f, 5f, 8f, 12f, 19f, 19f); canvas.drawRect(5f, 5f, 8f, 19f, p) }
                "shuffle" -> {
                    line(3f, 7f, 8f, 7f); line(8f, 7f, 15f, 17f); line(15f, 17f, 18f, 17f)
                    line(3f, 17f, 8f, 17f); line(8f, 17f, 15f, 7f); line(15f, 7f, 18f, 7f)
                    shape(17f, 4f, 22f, 7f, 17f, 10f); shape(17f, 14f, 22f, 17f, 17f, 20f)
                }
                "repeat" -> {
                    line(5f, 7f, 18f, 7f); line(5f, 7f, 5f, 12f); line(6f, 17f, 19f, 17f); line(19f, 17f, 19f, 12f)
                    shape(16f, 3f, 21f, 7f, 16f, 11f); shape(8f, 13f, 3f, 17f, 8f, 21f)
                }
            }
            canvas.restore()
        }
        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(filter: ColorFilter?) {}
        @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    private fun clock(ms: Long) = "%d:%02d".format(ms / 60000, ms / 1000 % 60)

    private fun nowPlaying() {
        val p = player ?: return
        if (current() == null) return
        val dialog = Dialog(this, android.R.style.Theme_Material_NoActionBar)
        fun iconButton(name: String, size: Int, pad: Int, onTap: () -> Unit) = ImageView(this).apply {
            setImageDrawable(icon(name)); setPadding(dp(pad), dp(pad), dp(pad), dp(pad))
            layoutParams = LinearLayout.LayoutParams(dp(size), dp(size)); setOnClickListener { onTap() }
        }
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; fitsSystemWindows = true; setPadding(dp(24), dp(8), dp(24), dp(16))
        }
        val topBar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        topBar.addView(label("⌄", 30f) { dialog.dismiss() }, LinearLayout.LayoutParams(0, -2, 1f))
        lateinit var speed: TextView
        speed = chip("${p.playbackParameters.speed}x") {
            val speeds = listOf(0.75f, 1f, 1.25f, 1.5f)
            val next = speeds[(speeds.indexOf(p.playbackParameters.speed) + 1) % speeds.size]
            p.setPlaybackSpeed(next)
            speed.text = "${next}x"
        }
        topBar.addView(speed)
        topBar.addView(chip("Queue") { showQueue() })
        page.addView(topBar)

        val side = minOf(resources.displayMetrics.widthPixels - dp(48), resources.displayMetrics.heightPixels * 38 / 100)
        val art = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        val words = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroller = ScrollView(this).apply { addView(words); visibility = View.GONE; isVerticalFadingEdgeEnabled = true }
        val stage = FrameLayout(this)
        stage.addView(art, FrameLayout.LayoutParams(side, side, Gravity.CENTER))
        stage.addView(scroller, -1, -1)
        // swipe the cover to change songs, double tap it to like
        var startX = 0f
        art.setOnTouchListener { _, e ->
            if (e.action == MotionEvent.ACTION_DOWN) startX = e.rawX
            if (e.action == MotionEvent.ACTION_UP) {
                val moved = e.rawX - startX
                if (moved < -dp(70)) p.seekToNextMediaItem()
                else if (moved > dp(70)) p.seekToPreviousMediaItem()
                else if (Math.abs(moved) < dp(12) && doubleTap("cover")) current()?.let {
                    Library.save(this, it.put("liked", 1).put("disliked", 0))
                    Toast.makeText(this, "Liked", Toast.LENGTH_SHORT).show()
                }
            }
            true
        }
        page.addView(stage, LinearLayout.LayoutParams(-1, 0, 1f))

        val title = label("", 22f).apply {
            isSingleLine = true; ellipsize = TextUtils.TruncateAt.MARQUEE; marqueeRepeatLimit = -1; isSelected = true
        }
        val artist = label("", 15f, Color.LTGRAY).apply { isSingleLine = true }
        val names = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        names.addView(title, -1, -2)
        names.addView(artist, -1, -2)
        val heading = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        heading.addView(names, LinearLayout.LayoutParams(0, -2, 1f))
        page.addView(heading)

        lateinit var like: ImageView
        lateinit var lyrics: ImageView
        fun showLiked(song: JSONObject) {
            val on = song.optInt("liked") == 1
            val tint = if (song.optInt("adored") == 1) Color.parseColor("#A855F7") else if (on) Color.RED else Color.WHITE
            like.setImageDrawable(icon(if (on) "heart" else "heartline", tint))
        }
        like = iconButton("heartline", 48, 11) {
            current()?.let {
                it.put("liked", 1 - it.optInt("liked")).put("adored", 0)
                Library.save(this, it.put("disliked", 0))
                showLiked(it)
            }
        }
        like.setOnLongClickListener { v ->
            current()?.let {
                val adore = 1 - it.optInt("adored")
                if (adore == 1) it.put("liked", 1)
                Library.save(this, it.put("adored", adore).put("disliked", 0))
                showLiked(it)
                v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                Toast.makeText(this, if (adore == 1) "Adored" else "No longer adored", Toast.LENGTH_SHORT).show()
            }
            true
        }
        lyrics = iconButton("lyrics", 48, 11) {
            val showing = scroller.visibility == View.VISIBLE
            scroller.visibility = if (showing) View.GONE else View.VISIBLE
            art.visibility = if (showing) View.VISIBLE else View.GONE
            lyrics.setImageDrawable(icon("lyrics", if (showing) Color.WHITE else GREEN))
        }
        val actions = listOf(like, iconButton("dislike", 48, 12) {
            current()?.let {
                Library.save(this, it.put("disliked", 1).put("liked", 0))
                Toast.makeText(this, "You'll see less of this", Toast.LENGTH_SHORT).show()
                p.seekToNextMediaItem()
            }
        }, lyrics,
            iconButton("playlist", 48, 11) { current()?.let { addToPlaylist(it.getString("uri")) } },
            iconButton("moon", 48, 12) { sleepTimer() },
            iconButton("more", 48, 11) { current()?.let(::details) })
        val pills = LinearLayout(this).apply { setPadding(0, dp(8), 0, dp(8)) }
        for ((i, b) in actions.withIndex()) {
            if (i > 0) pills.addView(Space(this), LinearLayout.LayoutParams(0, 1, 1f))
            pills.addView(b)
        }
        page.addView(pills, -1, -2)

        val bar = WaveBar(this, GREEN) { if (p.duration > 0) p.seekTo((it * p.duration).toLong()) }
        page.addView(FlowWave(this, GREEN, { bar.level() }, { p.isPlaying }), -1, dp(44))
        page.addView(bar, -1, dp(56))
        val elapsed = label("0:00", 12f, Color.LTGRAY)
        val total = label("0:00", 12f, Color.LTGRAY).apply { gravity = Gravity.END }
        val times = LinearLayout(this)
        times.addView(elapsed, LinearLayout.LayoutParams(0, -2, 1f))
        times.addView(total)
        page.addView(times)

        lateinit var shuffle: ImageView
        lateinit var repeat: ImageView
        shuffle = iconButton("shuffle", 48, 12) { smartShuffle() }
        repeat = iconButton("repeat", 48, 12) {
            p.repeatMode = when (p.repeatMode) {
                Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                else -> Player.REPEAT_MODE_OFF
            }
            Toast.makeText(this, when (p.repeatMode) {
                Player.REPEAT_MODE_ALL -> "Repeat: whole list"
                Player.REPEAT_MODE_ONE -> "Repeat: this song"
                else -> "Repeat off"
            }, Toast.LENGTH_SHORT).show()
        }
        val play = iconButton("pause", 76, 22) { toggle() }.apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.WHITE) }
        }
        val controls = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val buttons = listOf(shuffle, iconButton("prev", 56, 12) { p.seekToPreviousMediaItem() }, play,
            iconButton("next", 56, 12) { p.seekToNextMediaItem() }, repeat)
        buttons.forEachIndexed { i, b ->
            if (i > 0) controls.addView(Space(this), LinearLayout.LayoutParams(0, 1, 1f))
            controls.addView(b)
        }
        page.addView(controls, -1, -2)
        dialog.setContentView(page)

        var songId = ""
        var tinted = ""
        var lineIndex = -2
        var times_ = listOf<Long>()
        var shift = 0L
        var fitted = false
        var lines = listOf<TextView>()
        fun load(song: JSONObject) {
            title.text = song.getString("title"); artist.text = song.optString("artist")
            showLiked(song)
            bar.load(song.getString("uri"))
            if (p.hasNextMediaItem()) bar.prepare(p.getMediaItemAt(p.nextMediaItemIndex).mediaId)
            cover(art, song.optString("art"))
            val timed = Regex("""\[(\d+):(\d+(?:\.\d+)?)](.*)""").findAll(song.optString("synced")).map {
                val (m, s, text) = it.destructured
                (m.toLong() * 60000 + (s.toDouble() * 1000).toLong()) to text.trim()
            }.toList()
            times_ = timed.map { it.first }
            shift = 0L; fitted = false
            val texts = if (timed.isNotEmpty()) timed.map { it.second.ifEmpty { "♪" } }
                else song.optString("lyrics").ifEmpty { "No lyrics yet.\nTap here to search the web." }.lines()
            words.removeAllViews()
            lines = texts.mapIndexed { i, text ->
                label(text, 21f, if (timed.isEmpty()) Color.WHITE else Color.GRAY) {
                    if (i < times_.size) p.seekTo(maxOf(0L, times_[i] + shift))
                    else if (song.optString("lyrics").isEmpty()) webLyrics(song)
                }.apply { setPadding(0, dp(10), 0, dp(10)); words.addView(this, -1, -2) }
            }
            lineIndex = -2
            scroller.scrollTo(0, 0)
            page.setBackgroundColor(BG)
            tinted = ""
        }
        var awake = false
        var size = 1f
        val tick = object : Runnable {
            override fun run() {
                val song = current()
                if (song == null) { dialog.dismiss(); return }
                // only counts while this screen is visible, so the phone still sleeps in the background
                val wanted = if (p.isPlaying) 1f else 0.86f
                if (size != wanted) {
                    size = wanted
                    art.animate().scaleX(wanted).scaleY(wanted).setDuration(260)
                }
                if (awake != p.isPlaying) {
                    awake = p.isPlaying
                    if (awake) dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    else dialog.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
                if (song.getString("uri") != songId) { songId = song.getString("uri"); load(song) }
                val url = song.optString("art")
                val bitmap = covers[url]
                if (bitmap != null && tinted != url) {
                    val c = Bitmap.createScaledBitmap(bitmap, 1, 1, true).getPixel(0, 0)
                    page.background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                        intArrayOf(Color.rgb(Color.red(c) / 2, Color.green(c) / 2, Color.blue(c) / 2), BG))
                    tinted = url
                }
                if (!fitted && bar.ready && times_.isNotEmpty() && p.duration > 0) {
                    fitted = true
                    if (!song.optBoolean("tapped") && getSharedPreferences("library", 0).getBoolean("align", true))
                        shift = bar.lyricShift(times_, p.duration)
                }
                val now = times_.indexOfLast { it + shift <= p.currentPosition }
                if (now != lineIndex) {
                    lines.getOrNull(lineIndex)?.setTextColor(Color.GRAY)
                    lines.getOrNull(now)?.let {
                        it.setTextColor(Color.WHITE)
                        scroller.smoothScrollTo(0, it.top - scroller.height / 3)
                    }
                    lineIndex = now
                }
                if (p.duration > 0) {
                    bar.progress = p.currentPosition.toFloat() / p.duration
                    total.text = clock(p.duration)
                }
                elapsed.text = clock(p.currentPosition)
                showLiked(song)
                actions[1].alpha = if (song.optInt("disliked") == 1) 1f else 0.4f
                val inList = Library.playlists(this@MainActivity).toString().contains(org.json.JSONObject.quote(songId).trim('"'))
                actions[3].alpha = if (inList) 1f else 0.4f
                actions[4].alpha = if (PlaybackService.sleeping) 1f else 0.4f
                play.setImageDrawable(icon(if (p.isPlaying) "pause" else "play", BG))
                shuffle.alpha = if (Library.smart(this@MainActivity)) 1f else 0.4f
                repeat.alpha = if (p.repeatMode == Player.REPEAT_MODE_OFF) 0.4f else 1f
                repeat.setImageDrawable(icon("repeat", if (p.repeatMode == Player.REPEAT_MODE_ONE) GREEN else Color.WHITE))
                ticker.postDelayed(this, 300)
            }
        }
        dialog.setOnDismissListener { ticker.removeCallbacks(tick); refresh(); if (folders == null) show(source) }
        dialog.window?.attributes?.windowAnimations = android.R.style.Animation_InputMethod
        dialog.show()
        tick.run()
    }

    private var queue = listOf<JSONObject>()

    private fun play(start: Int, from: String? = openPlaylist) {
        queue = shown
        val first = queue[start]
        val smart = Library.smart(this)
        val order = if (smart) Library.mix(this, queue, first) else queue
        begin(order, if (smart) 0 else start, from)
    }

    private fun playShuffled(songs: List<JSONObject>) {
        if (songs.isEmpty()) return
        queue = songs
        begin(Library.mix(this, songs, songs.random()), 0, openPlaylist)
    }

    private fun begin(order: List<JSONObject>, start: Int, from: String?) {
        val p = player ?: return
        val mine = p.upcoming().filter { it.by() == "you" }
        val items = order.map { songItem(it) }.toMutableList()
        val mineIds = mine.map { it.mediaId }.toSet()
        // songs you queued stay next, whatever you start
        val later = items.drop(start + 1).filter { it.mediaId !in mineIds }
        val all = items.take(start + 1) + mine.filter { it.mediaId != items[start].mediaId } + later
        getSharedPreferences("library", 0).edit().putString("queueFrom", from ?: "your songs").apply()
        p.shuffleModeEnabled = false
        p.setMediaItems(all, start, 0)
        p.repeatMode = repeatFor(this)
        p.prepare()
        p.play()
    }

    /** Plays a playlist straight from the Library list. */
    private fun startPlaylist(name: String) {
        val songs = Library.playlist(this, name)
        if (songs.isEmpty()) {
            openList(name)
            addSongs(name)
            return
        }
        val before = shown
        shown = songs
        play(0, name)
        shown = before
        Toast.makeText(this, "Playing $name", Toast.LENGTH_SHORT).show()
    }

    /** Smart shuffle: reorders the other songs around the one playing, without interrupting it. */
    private fun smartShuffle() {
        val p = player ?: return
        val on = !Library.smart(this)
        Library.setSmart(this, on)
        val id = p.currentMediaItem?.mediaId ?: return
        val from = queue.ifEmpty { Library.songs(this) }
        val at = from.indexOfFirst { it.getString("uri") == id }
        val next = if (on) Library.mix(this, from, current() ?: return) else from.drop(at + 1) + from.take(maxOf(at, 0))
        p.shuffleModeEnabled = false
        val mine = p.upcoming().filter { it.by() == "you" }
        val skip = mine.map { it.mediaId }.toSet() + id
        p.replaceMediaItems(p.currentMediaItemIndex + 1, p.mediaItemCount,
            mine + next.filter { it.getString("uri") !in skip }.map { songItem(it) })
        Toast.makeText(this, if (on) "Smart shuffle: follows this song's mood and language" else "Shuffle off", Toast.LENGTH_SHORT).show()
    }

    private fun current(): JSONObject? {
        val playing = player?.currentMediaItem ?: return null
        return Library.song(this, playing.mediaId) ?: JSONObject().put("uri", playing.mediaId)
            .put("title", playing.mediaMetadata.title?.toString() ?: "Unknown song")
            .put("artist", playing.mediaMetadata.artist?.toString() ?: "")
            .put("art", playing.mediaMetadata.artworkUri?.toString() ?: "")
    }

    private fun pick() = startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = "*/*"
        putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("audio/*", "video/mp4"))
        putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
    }, 2)

    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        super.onActivityResult(request, result, data)
        val picture = data?.data
        if (request in 4..8) {
            if (result == RESULT_OK && picture != null)
                handleTool(request, picture) { if (folders == null && openPlaylist == null) show(library()) }
            return
        }
        if (request == 3 && result == RESULT_OK && picture != null) {
            if (!Library.setCover(this, coverFor, picture))
                Toast.makeText(this, "Couldn't open that picture", Toast.LENGTH_SHORT).show()
            if (folders == null) show(library().filter { s -> source.any { it.getString("uri") == s.getString("uri") } })
            refresh()
        }
        if (request != 2 || result != RESULT_OK || data == null) return
        val clip = data.clipData
        val uris = if (clip != null) List(clip.itemCount) { clip.getItemAt(it).uri } else listOfNotNull(data.data)
        Toast.makeText(this, "Matching ${uris.size} song(s)…", Toast.LENGTH_LONG).show()
        thread {
            for (uri in uris) try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (Library.songs(this).any { it.getString("uri") == uri.toString() }) continue
                val song = Library.read(this, uri)
                val old = song.optString("art")
                Library.match(song)
                Library.keepArt(this, song, old)
                Library.save(this, song)
                runOnUiThread { show(library()) }
                Thread.sleep(3000) // stay within the iTunes rate limit
            } catch (e: Exception) {
                android.util.Log.w("Add", "couldn't add a song", e)
            }
        }
    }

    /** The ⋮ menu: a sheet that slides up from the bottom. */
    private fun details(song: JSONObject) {
        val sheet = Dialog(this, android.R.style.Theme_Material_Dialog_NoActionBar)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(16), dp(16), dp(8))
            background = GradientDrawable().apply {
                setColor(CARD); val r = dp(24).toFloat()
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            }
        }
        box.addView(View(this).apply { background = GradientDrawable().apply { setColor(Color.GRAY); cornerRadius = dp(3).toFloat() } },
            LinearLayout.LayoutParams(dp(40), dp(5)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(14) })
        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, 0, 0, dp(12)) }
        val art = ImageView(this)
        cover(art, song.optString("art"))
        head.addView(art, dp(60), dp(60))
        head.addView(label("${song.getString("title")}\n${song.optString("artist")} · ${song.optString("genre")}", 15f),
            LinearLayout.LayoutParams(0, -2, 1f))
        box.addView(head)
        val uri = song.getString("uri")
        fun fresh() = Library.songs(this).find { it.getString("uri") == uri } ?: song
        fun row(picture: String, text: String, color: Int = Color.WHITE, onTap: () -> Unit) =
            box.addView(label(text, 16f, color) { sheet.dismiss(); onTap() }.apply {
                val d = icon(picture, if (color == Color.WHITE) GREEN else color).apply { setBounds(0, 0, dp(20), dp(20)) }
                setCompoundDrawables(d, null, null, null); compoundDrawablePadding = dp(18)
                setPadding(dp(16), dp(14), dp(16), dp(14))
                background = GradientDrawable().apply { setColor(Color.argb(18, 255, 255, 255)); cornerRadius = dp(16).toFloat() }
            }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) })
        fun flag(key: String) {
            val s = fresh()
            Library.save(this, s.put(key, 1 - s.optInt(key)).put("disliked", 0))
        }
        row("shuffle", "Start a mix from this song") { startMix(fresh()) }
        row("next", "Play next") { playNext(song) }
        row("playlist", "Add to queue") { addToQueue(listOf(song)) }
        row("heart", if (song.optInt("liked") == 1) "Unlike" else "Like") { flag("liked") }
        row("star", if (song.optInt("adored") == 1) "Stop adoring" else "Adore") { flag("adored") }
        row("library", "Add to playlist") { addToPlaylist(uri) }
        row("lyrics", "Show lyrics") {
            AlertDialog.Builder(this).setTitle(song.getString("title"))
                .setMessage(fresh().optString("lyrics", "No lyrics found")).setPositiveButton("Close", null).show()
        }
        row("lyrics", "Edit or search lyrics") { editLyrics(fresh()) }
        row("lyrics", "Share lyrics card") { lyricsCard(fresh()) }
        val vibe = Library.vibeName(song)
        row("note", if (vibe.isEmpty()) "Set mood" else "Mood: $vibe") { pickVibe(::fresh) }
        row("note", "Change genre") {
            val input = EditText(this).apply { setText(song.optString("genre")) }
            AlertDialog.Builder(this).setTitle("Genre").setView(input).setPositiveButton("Save") { _, _ ->
                Library.save(this, fresh().put("genre", input.text.toString().trim()))
            }.show()
        }
        row("home", "Choose cover picture") {
            coverFor = uri
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"), 3)
        }
        row("search", "Fix match") { fix(fresh()) }
        row("play", "Find on YouTube Music") { openYouTubeMusic("${song.optString("artist")} ${song.getString("title")}") }
        row("close", "Delete from My Music", Color.parseColor("#FF6B6B")) {
            AlertDialog.Builder(this).setTitle("Delete from My Music?").setMessage("The audio file stays on your phone.")
                .setNegativeButton("Cancel", null).setPositiveButton("Delete") { _, _ -> delete(uri) }.show()
        }
        sheet.setContentView(ScrollView(this).apply { addView(box) })
        sheet.window?.apply {
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.BOTTOM); setLayout(-1, -2)
        }
        sheet.show()
    }

    private fun pickVibe(fresh: () -> JSONObject) {
        val own = Library.ownVibes(this)
        val saved = Library.vibes.map { it.first } + own
        val names = Library.vibes.map { it.second } + own
        fun set(value: String?) {
            val song = fresh()
            if (value == null) song.remove("vibe") else song.put("vibe", value)
            Library.save(this, song)
        }
        sheet("Mood of this song", (names + "Not set" + "+ New mood").toTypedArray()) { i ->
            if (i < saved.size) set(saved[i]) else if (i == saved.size) set(null) else {
                val input = EditText(this).apply { hint = "Mood name"; setSingleLine() }
                AlertDialog.Builder(this).setTitle("New mood").setView(input).setNegativeButton("Cancel", null)
                    .setPositiveButton("Create") { _, _ ->
                        val name = input.text.toString().trim()
                        // single letters are how the built-in moods are saved
                        if (name.length < 2) Toast.makeText(this, "Use at least 2 letters", Toast.LENGTH_SHORT).show()
                        else {
                            val built = Library.vibes.find { it.second.equals(name, true) }?.first
                            val existing = own.find { it.equals(name, true) }
                            if (built == null && existing == null) Library.addVibes(this, listOf(name))
                            set(built ?: existing ?: name)
                        }
                    }.show()
            }
        }
    }

    private fun fix(song: JSONObject) {
        val input = EditText(this).apply { setText(song.optString("query")) }
        AlertDialog.Builder(this).setTitle("Artist - Song name").setView(input)
            .setPositiveButton("Search") { _, _ ->
                song.put("query", input.text.toString())
                thread {
                    val found = Library.candidates(song)
                    runOnUiThread { choose(song, found) }
                }
            }
            .setNeutralButton("Just rename") { _, _ ->
                val typed = input.text.toString()
                val old = song.optString("art")
                song.put("query", typed).put("title", typed.substringAfter(" - ").trim())
                    .put("artist", if (" - " in typed) typed.substringBefore(" - ").trim() else "")
                for (k in listOf("album", "genre", "lyrics", "synced", "art")) song.remove(k)
                Library.keepArt(this, song, old)
                Library.save(this, song)
                show(library())
                findLyrics(song)
            }.show()
    }

    private fun choose(song: JSONObject, found: List<JSONObject>) {
        if (found.isEmpty()) {
            Toast.makeText(this, "No results. Try another spelling or Just rename.", Toast.LENGTH_LONG).show()
            return
        }
        val names = found.map { "${it.optString("trackName")}\n${it.optString("artistName")} · ${it.optString("source", "iTunes")}" }.toTypedArray()
        sheet("Which one is it?", names) { i ->
            thread {
                val old = song.optString("art")
                Library.apply(song, found[i])
                Library.keepArt(this, song, old)
                Library.save(this, song)
                runOnUiThread { show(library()); refresh() }
            }
        }
    }

    private fun findLyrics(song: JSONObject) {
        thread {
            val found = Library.lyrics(song)
            Library.save(this, song)
            runOnUiThread {
                Toast.makeText(this, if (found) "Lyrics saved. Reopen the player to see them." else "No lyrics found", Toast.LENGTH_LONG).show()
            }
        }
    }

    /** Plays the song and records when you tap each line: exact timing, even over music. */
    private fun tapSync(song: JSONObject) {
        val p = player ?: return
        val lines = song.optString("lyrics").lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty() || p.currentMediaItem?.mediaId != song.getString("uri")) {
            Toast.makeText(this, "Play this song and add its lyrics first", Toast.LENGTH_LONG).show()
            return
        }
        var next = 0
        val timed = StringBuilder()
        val text = label(lines[0], 22f).apply { gravity = Gravity.CENTER; setPadding(dp(24), dp(32), dp(24), dp(32)) }
        val dialog = AlertDialog.Builder(this).setTitle("Tap when this line starts").setView(text)
            .setPositiveButton("Tap", null).setNegativeButton("Cancel", null).show()
        p.seekTo(0)
        p.play()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val ms = p.currentPosition
            timed.append("[%d:%d.%02d]".format(java.util.Locale.US, ms / 60000, ms / 1000 % 60, ms / 10 % 100).replaceFirst(Regex(":(\\d)\\."), ":0$1."))
            timed.append(lines[next]).append('\n')
            next++
            if (next < lines.size) text.text = lines[next] else {
                Library.save(this, song.put("synced", timed.toString()).put("tapped", true))
                dialog.dismiss()
                Toast.makeText(this, "Timing saved. Reopen the player to see it.", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun editLyrics(song: JSONObject) {
        val input = EditText(this).apply { setText(song.optString("lyrics")); hint = "Paste lyrics here"; maxLines = 12 }
        AlertDialog.Builder(this).setTitle("Lyrics").setView(input)
            .setPositiveButton("Save") { _, _ ->
                song.put("lyrics", input.text.toString())
                song.remove("synced")
                Library.save(this, song)
            }
            .setNeutralButton("Search again") { _, _ -> findLyrics(song) }
            .setNegativeButton("Tap to sync") { _, _ -> tapSync(song) }.show()
    }

    private fun sleepTimer() {
        val minutes = intArrayOf(0, -1, 15, 30, 45, 60)
        sheet("🌙   Stop music after", arrayOf("Off", "End of this song", "15 minutes", "30 minutes", "45 minutes", "1 hour", "Custom…")) { i ->
            if (i == 6) customSleep() else {
                PlaybackService.sleep(minutes[i])
                Toast.makeText(this, when (i) {
                    0 -> "Sleep timer off"
                    1 -> "Stopping after this song"
                    else -> "Stopping in ${minutes[i]} minutes"
                }, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun customSleep() {
        val input = EditText(this).apply { hint = "Minutes"; inputType = InputType.TYPE_CLASS_NUMBER }
        AlertDialog.Builder(this).setTitle("Stop music after").setView(input)
            .setPositiveButton("Start") { _, _ ->
                val minutes = input.text.toString().toIntOrNull() ?: 0
                if (minutes in 1..600) {
                    PlaybackService.sleep(minutes)
                    Toast.makeText(this, "Stopping in $minutes minutes", Toast.LENGTH_SHORT).show()
                } else Toast.makeText(this, "Enter 1 to 600 minutes", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null).show()
    }
}
