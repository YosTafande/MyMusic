<div align="center">

# 🎵 My Music

**An Android music player for the songs already on your phone.**
It finds covers and lyrics, plays in the background, and learns what you like.

[![Download APK](https://img.shields.io/badge/Download-APK-1DB954?style=for-the-badge&logo=android&logoColor=white)](https://github.com/YosTafande/MyMusic/releases/latest/download/MyMusic.apk)

Android 8.0 or newer · No account · No ads

</div>

<p align="center">
  <img src="docs/screenshots/home.png" width="19%" alt="Song list">
  <img src="docs/screenshots/player.png" width="19%" alt="Player">
  <img src="docs/screenshots/lyrics.png" width="19%" alt="Synced lyrics">
  <img src="docs/screenshots/queue.png" width="19%" alt="Queue">
  <img src="docs/screenshots/themes.png" width="19%" alt="Theme picker">
</p>

## Install
1. Tap **Download APK** above on your phone.
2. Open the file. If Android asks, allow your browser to install apps.
3. Open My Music, tap **+ Add music** and pick songs or a whole folder.

## Features

### 📚 Your library
- Add single songs or whole folders. Folders are checked for new songs when you open the app.
- Search by title, artist, album or lyrics, including by sound between Arabic and English names.
- Playlists, liked songs, genres, mixes and a sort order that's remembered.
- Hold a song to select several at once.
- Deleting a song only removes it from the app. The file stays on your phone.

### ✨ Discover
- Suggests songs you don't have, by artists like the ones you listen to (from Deezer).
- Opens YouTube inside the app, already searching for the song, or in YouTube Music. No account or key.
- Needs internet. YouTube may show ads, and the video stops when you leave the screen.

### ▶️ Playing
- Background playback with notification, lock screen and Bluetooth controls, plus a like button.
- Waveform timeline, resume where you left off, and a home screen widget.
- Equalizer, bass boost, fading, skip silence, playback speed and sleep timer.
- The screen stays on while the player is open and playing.

### 🔀 A queue that makes sense
1. **Your queue:** songs you added yourself. They stay when you start another list.
2. **Next from…:** the rest of the list you started.
3. **Picked for you:** more songs that suit what's playing. You can switch this off.

Hold and drag to reorder, double tap to play. The queue is still there after you close the app.

### 💜 It learns your taste
- **Heart** a song to like it. **Hold** the heart to adore it. **Thumbs down** to push it away.
- Picks use what you finish, skip and queue, the artist and genre, and the time of day.
- Moods: Auto, Car, Chill, Workout and Focus.

### 📝 Lyrics
- Found online, or paste your own. Timed lyrics follow the song.
- **Tap to sync** to time the lines yourself.
- Turn a few lines into a **picture to share** (Android 10 or newer).

### ✨ More
Themes with any accent colour, weekly stats, custom covers, undo, and backup by hand or every week.

## Privacy
Your library, playlists and listening history stay on your phone. To find covers, details and lyrics, the app sends song and artist names to these services:

| What | Where from |
|---|---|
| Song details | iTunes, Deezer |
| Covers | Your file, iTunes, Deezer, your own picture |
| Genre | iTunes, MusicBrainz, Deezer |
| Lyrics | LRCLIB, lyrics.ovh |

Matches can be wrong. Use **Fix match**, **Just rename** or **Change genre** in a song's menu.

## Built with AI
AI (Claude, by Anthropic) was heavily used to build this app. It wrote the code, guided by the owner's ideas, testing and feedback. It's a hobby project, so expect the odd bug.

## Build it yourself
With JDK 17, the Android SDK and Gradle 8.9:

```
gradle assembleRelease
```

The APK ends up in `app/build/outputs/apk/release/`. Your build is signed with your own debug key, so it can't install over an official release.
