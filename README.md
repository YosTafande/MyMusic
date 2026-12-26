# My Music

An Android music player for the audio files already on your phone. It finds song details, covers and lyrics, plays in the background, and learns what you like.

## Built with AI
**AI (Claude, by Anthropic) was heavily used to develop this app.** It wrote the code guided by the project owner’s ideas, testing and feedback. So treat it as a hobby project and expect bugs tho I myself found None Till Now.

## Features

### Library
- Add single MP4/M4A files or whole folders. Added folders are checked for new songs when you open the app.
- Search by title, artist, album or lyrics, with sound-based matching between Arabic and English names.
- Sort, genre filter, playlists, liked songs and song counts.
- Play, shuffle, queue or rename a playlist by holding it. Search while adding songs to one.
- Your sort order is remembered, and lists show their total playing time.
- Deleting a song removes it from the app only. The audio file stays on your phone.

### Playback
- Background playback with notification, lock screen and Bluetooth controls.
- Swipe the mini player to change songs. Swipe a song right to play it next. Double tap a song in the queue to play it.
- Smart shuffle, repeat, playback speed, sleep timer (including “end of this song”), fading, equalizer and bass boost.
- The screen stays on while the player is open and playing.
- Hold and drag to reorder the queue.
- Waveform timeline, wave animation, resume where you left off, and a home screen widget.

### Extras
- **Select many songs:** hold one, tap others, then add them to a playlist or the queue.
- **Lyrics card:** from a song's menu, pick up to 6 lines and share them as a picture.
- **Skip silence:** Settings, then Sound.

### Queue
- **Your queue** plays first: songs added with Play next or Add to queue. Starting another list keeps them.
- Then the rest of the list you started, then **Picked for you** (autoplay, can be switched off).
- Hold and drag to reorder. The queue is remembered after you close the app.
- Picks lean towards the artist and genre playing and what you usually finish after it.

### Handy
- One **+ Add music** button for single songs or a whole folder.
- Like from the notification, **Undo** after removing, and **Go to playing** in song lists.
- Optional weekly automatic backup (Settings, then Backup).

### Likes and recommendations
- **Heart** likes a song (red). **Hold** the heart to adore it (purple): it isn’t repeated by ranking for a few hours, and may return when you keep skipping.
- **Thumbs down** pushes a song to the bottom in every mood.
- Ranking uses plays, likes, skips, artist, genre and recent listening. Skips count against a song only in that mood, after repeats.
- Moods: Auto, Car, Chill, Workout, Focus. Auto reacts to what you skip and finish; it can’t know how you feel.

### Lyrics
- Searched on LRCLIB, then lyrics.ovh. You can paste or edit them.
- Timed lyrics follow the song. **Tap to sync** lets you time each line yourself.
- **Fit lyrics to pauses** (in Tools) nudges timing automatically and can be switched off.

### Other tools
Backup and restore, weekly stats, app colors, and custom cover pictures.

## Online sources
| Data | Sources |
|---|---|
| Song details | iTunes, Deezer |
| Covers | Your file, iTunes, Deezer, your own picture |
| Genre | iTunes, MusicBrainz, Deezer, then a guess from your listening |
| Lyrics | LRCLIB, lyrics.ovh |

No API keys are needed. Searches send song and artist names to these services. Results can be wrong; use **Fix match**, **Just rename** or **Change genre**.
