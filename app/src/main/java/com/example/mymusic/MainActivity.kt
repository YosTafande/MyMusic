package com.example.mymusic

import android.app.*
import android.content.*
import android.graphics.*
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
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

private val BG = Color.parseColor("#121212")
private val CARD = Color.parseColor("#282828")
private val GREEN = Color.parseColor("#1DB954")

class MainActivity : Activity() {
    private var player: MediaController? = null
    private var source = listOf<JSONObject>()
    private var shown = listOf<JSONObject>()
    private var filter = ""
    private val covers = ConcurrentHashMap<String, Bitmap>()
    private val ticker = Handler(Looper.getMainLooper())
    private lateinit var list: ListView
    private lateinit var header: TextView
    private var folders: List<String>? = null
    private var openPlaylist: String? = null
    private lateinit var miniArt: ImageView
    private lateinit var miniText: TextView
    private lateinit var miniPlay: TextView

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun round(color: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(24).toFloat() }

    private fun label(value: String, size: Float, color: Int = Color.WHITE, onTap: (() -> Unit)? = null) =
        TextView(this).apply {
            text = value; textSize = size; setTextColor(color); setPadding(dp(8), dp(6), dp(8), dp(6))
            if (onTap != null) setOnClickListener { onTap() }
        }

    private fun chip(value: String, onTap: () -> Unit) = label(value, 14f, Color.WHITE, onTap).apply {
        background = round(CARD); setPadding(dp(16), dp(8), dp(16), dp(8))
        layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) }
    }

    private fun cover(view: ImageView, url: String) {
        view.tag = url
        view.setBackgroundColor(CARD)
        view.setImageBitmap(covers[url])
        if (url.isEmpty() || covers[url] != null) return
        thread {
            try {
                val bitmap = URL(url).openStream().use(BitmapFactory::decodeStream)
                covers[url] = bitmap
                runOnUiThread { if (view.tag == url) view.setImageBitmap(bitmap) }
            } catch (_: Exception) { }
        }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.statusBarColor = BG
        window.navigationBarColor = BG
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; fitsSystemWindows = true
            setBackgroundColor(BG); setPadding(dp(12), 0, dp(12), 0)
        }
        header = label("Home", 26f).apply { typeface = Typeface.DEFAULT_BOLD }
        root.addView(header)
        val searchBox = EditText(this).apply {
            hint = "Search songs or artists"; setSingleLine(); setTextColor(Color.WHITE); setHintTextColor(Color.GRAY)
            background = round(CARD); setPadding(dp(16), dp(10), dp(16), dp(10))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) { filter = s.toString(); show(source) }
            })
        }
        root.addView(searchBox)
        val chips = LinearLayout(this).apply { setPadding(0, dp(10), 0, dp(10)) }
        chips.addView(chip("All") { show(Library.songs(this)) })
        chips.addView(chip("For you") { show(Library.recommended(this)) })
        lateinit var mood: TextView
        mood = chip("Mood: ${Library.mood(this)}") {
            AlertDialog.Builder(this).setItems(Library.moods) { _, i ->
                Library.setMood(this, Library.moods[i])
                mood.text = "Mood: ${Library.moods[i]}"
                show(Library.recommended(this))
            }.show()
        }
        chips.addView(mood)
        chips.addView(chip("+ Add") { pick() })
        val chipBar = HorizontalScrollView(this).apply { addView(chips) }
        root.addView(chipBar)
        list = ListView(this).apply { divider = null }
        root.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))

        val mini = LinearLayout(this).apply {
            background = round(CARD); gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12), dp(8), dp(12), dp(8))
            setOnClickListener { nowPlaying() }
        }
        miniArt = ImageView(this)
        miniText = label("Nothing playing", 14f).apply { maxLines = 2 }
        miniPlay = label("▶", 24f) { toggle() }
        mini.addView(miniArt, dp(44), dp(44))
        mini.addView(miniText, LinearLayout.LayoutParams(0, -2, 1f))
        mini.addView(miniPlay)
        root.addView(mini)
        val nav = LinearLayout(this)
        val tabs = listOf("Home", "Search", "Library")
        val buttons = mutableListOf<TextView>()
        fun open(tab: String) {
            header.text = tab
            openPlaylist = null
            searchBox.visibility = if (tab == "Search") View.VISIBLE else View.GONE
            chipBar.visibility = if (tab == "Home") View.VISIBLE else View.GONE
            searchBox.setText("")
            if (tab == "Library") showPlaylists() else show(Library.songs(this))
            buttons.forEachIndexed { i, b -> b.setTextColor(if (tabs[i] == tab) GREEN else Color.GRAY) }
        }
        for (tab in tabs) {
            val b = label(tab, 14f) { open(tab) }.apply { gravity = Gravity.CENTER; setPadding(0, dp(14), 0, dp(14)) }
            buttons.add(b)
            nav.addView(b, LinearLayout.LayoutParams(0, -2, 1f))
        }
        root.addView(nav)
        setContentView(root)

        list.setOnItemClickListener { _, _, i, _ ->
            val names = folders
            if (names == null) play(i) else if (i == 0) newPlaylist { showPlaylists() } else {
                openPlaylist = names[i - 1]
                header.text = names[i - 1]
                show(Library.playlist(this, names[i - 1]))
            }
        }
        list.setOnItemLongClickListener { _, _, i, _ ->
            val names = folders
            if (names == null) details(shown[i]) else if (i > 0) AlertDialog.Builder(this)
                .setTitle("Delete ${names[i - 1]}?").setNegativeButton("Cancel", null)
                .setPositiveButton("Delete") { _, _ ->
                    Library.savePlaylists(this, Library.playlists(this).apply { remove(names[i - 1]) })
                    showPlaylists()
                }.show()
            true
        }
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 1)
        val future = MediaController.Builder(this, SessionToken(this, ComponentName(this, PlaybackService::class.java))).buildAsync()
        future.addListener({
            player = future.get()
            player?.addListener(object : Player.Listener {
                override fun onEvents(p: Player, events: Player.Events) = refresh()
            })
            refresh()
        }, mainExecutor)
        open("Home")
    }

    private fun showPlaylists() {
        val names = Library.playlists(this).keys().asSequence().toList()
        folders = names
        list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, listOf("+ New playlist") + names)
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
        AlertDialog.Builder(this).setItems(items) { _, i ->
            val done = { name: String ->
                Library.toggleInPlaylist(this, name, uri)
                openPlaylist?.let { show(Library.playlist(this, it)) }
                if (folders != null) showPlaylists()
            }
            if (i < names.size) done(names[i]) else newPlaylist(done)
        }.show()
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

    private fun toggle() { player?.let { if (it.isPlaying) it.pause() else it.play() } }

    private fun refresh() {
        val song = current()
        miniText.text = song?.let { "${it.getString("title")}\n${it.optString("artist")}" } ?: "Nothing playing"
        miniPlay.text = if (player?.isPlaying == true) "❚❚" else "▶"
        cover(miniArt, song?.optString("art") ?: "")
    }

    private fun show(songs: List<JSONObject>) {
        folders = null
        source = songs
        shown = songs.filter { "${it.getString("title")} ${it.optString("artist")}".contains(filter, true) }
        list.adapter = object : BaseAdapter() {
            override fun getCount() = shown.size
            override fun getItem(i: Int) = shown[i]
            override fun getItemId(i: Int) = i.toLong()
            override fun getView(i: Int, old: View?, parent: ViewGroup): View {
                val row = LinearLayout(this@MainActivity).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(6), 0, dp(6)) }
                val art = ImageView(this@MainActivity)
                cover(art, shown[i].optString("art"))
                val words = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(6), 0, 0, 0) }
                words.addView(label(shown[i].getString("title"), 16f).apply { setPadding(dp(8), 0, 0, 0); maxLines = 1 })
                words.addView(label(shown[i].optString("artist"), 13f, Color.GRAY).apply { setPadding(dp(8), 0, 0, 0); maxLines = 1 })
                row.addView(art, dp(52), dp(52))
                row.addView(words)
                return row
            }
        }
    }

    private fun nowPlaying() {
        val p = player ?: return
        if (current() == null) return
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(BG); fitsSystemWindows = true
            gravity = Gravity.CENTER; setPadding(dp(24), dp(24), dp(24), dp(24))
        }
        val art = ImageView(this)
        val title = label("", 22f).apply { gravity = Gravity.CENTER; maxLines = 2 }
        val artist = label("", 15f, Color.GRAY).apply { gravity = Gravity.CENTER }
        val bar = SeekBar(this).apply {
            progressTintList = android.content.res.ColorStateList.valueOf(GREEN)
            thumbTintList = progressTintList
        }
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, value: Int, fromUser: Boolean) { if (fromUser) p.seekTo(value * 1000L) }
            override fun onStartTrackingTouch(s: SeekBar) {}
            override fun onStopTrackingTouch(s: SeekBar) {}
        })
        val play = label("▶", 44f, GREEN) { toggle() }
        val controls = LinearLayout(this).apply { gravity = Gravity.CENTER }
        controls.addView(label("⏮", 34f) { p.seekToPreviousMediaItem() })
        controls.addView(play)
        controls.addView(label("⏭", 34f) { p.seekToNextMediaItem() })
        val lyric = label("", 18f, GREEN).apply { gravity = Gravity.CENTER; minLines = 2; maxLines = 2 }
        page.addView(art, dp(260), dp(260))
        for (v in listOf(title, artist, lyric, bar, controls)) page.addView(v, -1, -2)
        page.addView(chip("Lyrics, like and details") { current()?.let(::details) })
        val dialog = Dialog(this, android.R.style.Theme_Material_NoActionBar)
        dialog.setContentView(page)
        val tick = object : Runnable {
            override fun run() {
                current()?.let {
                    title.text = it.getString("title"); artist.text = it.optString("artist")
                    lyric.text = Library.line(it.optString("synced"), p.currentPosition)
                    if (art.tag != it.optString("art")) cover(art, it.optString("art"))
                }
                if (p.duration > 0) { bar.max = (p.duration / 1000).toInt(); bar.progress = (p.currentPosition / 1000).toInt() }
                play.text = if (p.isPlaying) "❚❚" else "▶"
                ticker.postDelayed(this, 500)
            }
        }
        dialog.setOnDismissListener { ticker.removeCallbacks(tick); if (folders == null) show(source) }
        dialog.show()
        tick.run()
    }

    private fun play(start: Int) {
        val p = player ?: return
        p.setMediaItems(shown.map { s ->
            val meta = MediaMetadata.Builder().setTitle(s.getString("title")).setArtist(s.optString("artist"))
                .setAlbumTitle(s.optString("album"))
            if (s.optString("art").isNotEmpty()) meta.setArtworkUri(Uri.parse(s.getString("art")))
            MediaItem.Builder().setMediaId(s.getString("uri")).setMediaMetadata(meta.build()).build()
        }, start, 0)
        p.prepare()
        p.play()
    }

    private fun current() = Library.songs(this).find { it.getString("uri") == player?.currentMediaItem?.mediaId }

    private fun pick() = startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = "*/*"
        putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("audio/*", "video/mp4"))
        putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
    }, 2)

    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        super.onActivityResult(request, result, data)
        if (request != 2 || result != RESULT_OK || data == null) return
        val clip = data.clipData
        val uris = if (clip != null) List(clip.itemCount) { clip.getItemAt(it).uri } else listOfNotNull(data.data)
        Toast.makeText(this, "Matching ${uris.size} song(s)…", Toast.LENGTH_LONG).show()
        thread {
            for (uri in uris) {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (Library.songs(this).any { it.getString("uri") == uri.toString() }) continue
                val song = Library.read(this, uri)
                val old = song.optString("art")
                Library.match(song)
                Library.keepArt(this, song, old)
                Library.save(this, song)
                runOnUiThread { show(Library.songs(this)) }
                Thread.sleep(3000) // stay within the iTunes rate limit
            }
        }
    }

    private fun details(song: JSONObject) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(40, 20, 40, 20) }
        val art = ImageView(this)
        box.addView(art, LinearLayout.LayoutParams(-1, 600))
        box.addView(TextView(this).apply {
            textSize = 16f
            text = "${song.optString("artist")}\n${song.optString("album")}\n\n${song.optString("lyrics", "No lyrics found")}"
        })
        box.addView(Button(this).apply {
            text = "Genre: ${song.optString("genre").ifEmpty { "unknown" }} (change)"
            setOnClickListener {
                val input = EditText(context).apply { setText(song.optString("genre")) }
                AlertDialog.Builder(context).setTitle("Genre").setView(input).setPositiveButton("Save") { _, _ ->
                    val s = Library.songs(context).first { it.getString("uri") == song.getString("uri") }
                    Library.save(context, s.put("genre", input.text.toString().trim()))
                    text = "Genre: ${s.getString("genre")} (change)"
                }.show()
            }
        }, 1)
        box.addView(Button(this).apply {
            text = "Playlists"
            setOnClickListener { addToPlaylist(song.getString("uri")) }
        }, 1)
        if (song.optString("art").isNotEmpty()) thread {
            try {
                val bitmap = URL(song.getString("art")).openStream().use(BitmapFactory::decodeStream)
                runOnUiThread { art.setImageBitmap(bitmap) }
            } catch (_: Exception) { }
        }
        var dialog: AlertDialog? = null
        box.addView(Button(this).apply {
            text = "Delete song"
            setOnClickListener {
                AlertDialog.Builder(context).setTitle("Delete from My Music?")
                    .setMessage("The audio file stays on your phone.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Delete") { _, _ -> delete(song.getString("uri")); dialog?.dismiss() }
                    .show()
            }
        }, 2)
        dialog = AlertDialog.Builder(this).setTitle(song.getString("title"))
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Close", null)
            .setNeutralButton(if (song.optInt("liked") == 1) "Unlike" else "Like") { _, _ ->
                // reload so play counts aren't overwritten
                val s = Library.songs(this).first { it.getString("uri") == song.getString("uri") }
                Library.save(this, s.put("liked", 1 - s.optInt("liked")))
            }
            .setNegativeButton("Fix match") { _, _ -> fix(song) }
            .show()
    }

    private fun fix(song: JSONObject) {
        val input = EditText(this).apply { setText(song.optString("query")) }
        AlertDialog.Builder(this).setTitle("Type the artist and song name").setView(input)
            .setPositiveButton("Search") { _, _ ->
                val query = input.text.toString()
                thread {
                    song.put("query", query)
                    val old = song.optString("art")
                    Library.match(song)
                    Library.keepArt(this, song, old)
                    Library.save(this, song)
                    runOnUiThread { show(Library.songs(this)) }
                }
            }.show()
    }
}
