# wme — watch movie easier

A simple Android video player. No ads. No internet permission.

## Features

- Folder list of all videos on the phone, with thumbnails
- Swipe left side up/down: brightness
- Swipe right side up/down: volume
- Swipe left/right: seek
- Double tap left/right: back/forward 10 seconds; double tap centre: play/pause
- Remembers where you stopped each video (resume)
- Audio track choice (for example English / Hindi)
- Subtitles: embedded tracks, `movie.srt` next to the video, or load any .srt/.vtt/.ass file
- Subtitle size, colour and background
- Speed 0.5x – 2x
- Screen lock (touch is blocked until you tap the lock icon)
- Picture in picture (small floating window), with play/pause button
- Rotation: auto by video shape, landscape, portrait, or rotate with phone
- Video size: fit, crop, stretch
- "Open with wme" from file managers and other apps
- Next/previous video in the same folder

Supported: MP4, MKV, WEBM, 3GP. Audio: AAC, MP3, Opus, plus AC3, E-AC3, DTS, TrueHD through FFmpeg.
Licence: the FFmpeg decoder (org.jellyfin.media3:media3-ffmpeg-decoder) is GPL-3.0, so wme is GPL-3.0.

## Build

Needs Java 17 and the Android SDK.

```bash
./gradlew assembleDebug      # app/build/outputs/apk/debug/app-debug.apk
./gradlew assembleRelease    # app/build/outputs/apk/release/app-release.apk
```

Release signing uses `keystore.properties` (not in git):

```
storeFile=/path/to/wme-release.jks
storePassword=...
keyAlias=wme
keyPassword=...
```

Keep the `.jks` file and passwords safe. Every update must be signed with the
same key, or friends must uninstall the old app first.

## Share with friends

1. Send `wme-v1.3.apk` (WhatsApp as a document, Google Drive, Telegram).
2. Friend taps the file. Android asks to allow "Install unknown apps" for that
   app (WhatsApp / Files / Chrome) once.
3. Tap Install. Play Protect may warn that the app is unknown. Tap "Install anyway".

For a new version: increase `versionCode` and `versionName` in
`app/build.gradle.kts`, build again, and send the new APK. It installs over the
old one and keeps resume positions.
