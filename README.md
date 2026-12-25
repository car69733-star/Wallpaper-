# Music Video Wallpaper (for BitChord)

An Android live wallpaper app (`com.example.wallpaper`) that plays the video or animated cover sent by the music app **BitChord**. It updates when BitChord sends the `com.example.TRACK` broadcast. If the video is missing or playback fails, it shows the cover.

## Contract with BitChord

| Item | Value |
| --- | --- |
| Package | `com.example.wallpaper` |
| Broadcast action | `com.example.TRACK` |
| Extra `url` | Video URL (HTTPS direct MP4/WebM file, or HTTPS HLS `.m3u8`). Use `""` for none. |
| Extra `cover` | Cover image URL (HTTPS) |
| Receiver | Exported manifest receiver in this app. No permission is required. |
| Allowed URLs | HTTPS only, host `youtu.be` only, including every redirect target |

### What BitChord must send

```kotlin
val intent = Intent("com.example.TRACK").apply {
    // Required on Android 8+ so this manifest receiver gets the broadcast in the background.
    setPackage("com.example.wallpaper")
    putExtra("url", videoUrl)
    putExtra("cover", coverUrl)
}
sendBroadcast(intent)
```

BitChord does not need a permission. The wallpaper app no longer declares or requests `com.example.permission.TRACK`.

### URL rules

Only HTTPS URLs on the allowed domains are accepted:

```
youtu.be
```

- The host must match `youtu.be` exactly. Subdomains such as `www.youtu.be` are not allowed.
- The scheme must be `https`. `http`, `file` and other schemes are rejected.
- Empty `url` (`""`) means "no video". The wallpaper shows the cover.
- Every redirect is checked again. A redirect to another domain or to HTTP is rejected.
- For direct video files and covers, the downloader checks each hop.
- For HLS playlists, the app uses its own HTTPS data source (`AllowedHttpsDataSource`). It checks the playlist URL, every segment URL and every redirect target.
- The allowed list is in `MediaUrl.ALLOWED_HOSTS` in `app/src/main/java/com/example/wallpaper/data/MediaUrl.kt`. Add domains there if BitChord uses more hosts.
- A YouTube page link such as `https://youtu.be/IJeSR-LJBnk` is an HTML page, not a video file. The app accepts it as an allowed URL, but the download and playback will probably fail and the cover will show. BitChord must send a direct media file or an HLS playlist URL on an allowed host.

## What the app does

- Saves both URLs (`url` and `cover`) and reloads the wallpaper on track change or app restart.
- Downloads on a background worker (WorkManager). A new broadcast replaces an old download.
- Rejects URLs that are not HTTPS or not on an allowed domain. Rejected URLs and the reason are shown in diagnostics.
- Direct video files are downloaded and cached: up to 5 videos and 200 MB. The active video is never evicted.
- HLS playlists (`.m3u8`) are streamed by Media3 ExoPlayer over HTTPS with a 150 MB segment cache.
- Uses Media3 ExoPlayer: muted (volume 0 and audio track disabled), looping, center-cropped.
- Pauses when the wallpaper is not visible and releases the player when the surface is destroyed.
- Shows the cover when `url` is empty, when the video URL is rejected, when the download fails, when the cached file is missing, or when playback fails.
- Draws video and cover with OpenGL ES on the same EGL surface. ExoPlayer writes frames into a `SurfaceTexture`, and the cover is drawn from a texture. So the cover still shows after video has used the surface.
- App screen has **Set wallpaper**, **Test video**, and diagnostics: last broadcast time, video URL, cover URL, rejected URLs, player state, last error.
- **Test video** uses its own public HTTPS sample MP4 and cover. It skips the domain allowlist but still requires HTTPS. Broadcasts from BitChord always use the allowlist.
- Lock screen support depends on the phone. The app is a normal `WallpaperService`; the system hosts the home screen, lock screen and preview engines. No extra code can force lock-screen live wallpapers on a phone that blocks them.

## Project files

```
settings.gradle.kts
build.gradle.kts
gradle.properties
gradlew / gradlew.bat
gradle/wrapper/gradle-wrapper.properties
gradle/wrapper/gradle-wrapper.jar
keystore.properties.example
.gitignore
.github/workflows/android.yml
app/build.gradle.kts
app/proguard-rules.pro
app/src/main/AndroidManifest.xml
app/src/main/res/layout/activity_main.xml
app/src/main/res/xml/wallpaper.xml
app/src/main/res/values/strings.xml
app/src/main/res/values/colors.xml
app/src/main/res/values/themes.xml
app/src/main/res/values-v27/themes.xml
app/src/main/res/values-v29/themes.xml
app/src/main/res/drawable/*.xml
app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml
app/src/main/java/com/example/wallpaper/MainActivity.kt
app/src/main/java/com/example/wallpaper/track/TrackContract.kt
app/src/main/java/com/example/wallpaper/track/TrackReceiver.kt
app/src/main/java/com/example/wallpaper/track/TrackUpdateScheduler.kt
app/src/main/java/com/example/wallpaper/track/TrackUpdateWorker.kt
app/src/main/java/com/example/wallpaper/data/AllowedHttpsDataSource.kt
app/src/main/java/com/example/wallpaper/data/MediaDownloader.kt
app/src/main/java/com/example/wallpaper/data/MediaUrl.kt
app/src/main/java/com/example/wallpaper/data/TrackStateStore.kt
app/src/main/java/com/example/wallpaper/data/TrackUpdater.kt
app/src/main/java/com/example/wallpaper/data/VideoCache.kt
app/src/main/java/com/example/wallpaper/util/CenterCrop.kt
app/src/main/java/com/example/wallpaper/util/CoverBitmapLoader.kt
app/src/main/java/com/example/wallpaper/wallpaper/GlWallpaperRenderer.kt
app/src/main/java/com/example/wallpaper/wallpaper/VideoWallpaperService.kt
app/src/test/java/com/example/wallpaper/data/MediaDownloaderTest.kt
app/src/test/java/com/example/wallpaper/data/MediaUrlTest.kt
app/src/test/java/com/example/wallpaper/data/VideoCacheTest.kt
app/src/test/java/com/example/wallpaper/util/CenterCropTest.kt
```

## Requirements

- Android Studio with Android SDK Platform 36 and Build-Tools 36.1.0, or the same SDK packages from the command line.
- JDK 17.
- Android 8.0 (API 26) or newer on the phone.

| Part | Version |
| --- | --- |
| Gradle | 8.13 |
| Android Gradle Plugin | 8.13.2 |
| Kotlin | 2.2.21 |
| compileSdk / targetSdk | 36 |
| minSdk | 26 |
| Media3 ExoPlayer + HLS | 1.11.2 |
| WorkManager | 2.10.5 |

## Build and install steps

### Android Studio

1. Open the project folder in Android Studio.
2. Let Gradle sync and install SDK 36 if asked.
3. Run **Build > Build Bundle(s) / APK(s) > Build APK(s)**.
4. Connect the phone with USB debugging and press **Run**.

### Command line

```bash
export JAVA_HOME=/path/to/jdk-17
export ANDROID_HOME=/path/to/Android/Sdk

./gradlew testDebugUnitTest --console=plain
./gradlew lintDebug --console=plain
./gradlew assembleDebug --console=plain
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

On Windows use `gradlew.bat`. If `ANDROID_HOME` is not set, create `local.properties` with `sdk.dir=/path/to/Android/Sdk`.

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`. For a release APK, add `keystore.properties` first (see `keystore.properties.example`), then run `./gradlew assembleRelease`.

## Test on the phone

1. Open the app.
2. Tap **Test video**. It downloads a public HTTPS sample MP4 and cover. The status card should change to ready.
3. Tap **Set wallpaper** and choose **Music Video Wallpaper**. Choose Home screen, or Home and lock screen if the phone offers it.
4. Go to the home screen. The sample video should loop, stay silent, fill the screen, and crop at the edges.
5. Open the diagnostics card in the app. It shows the last broadcast time, URLs, rejected URLs, player state and last error. No Logcat is needed.
6. In BitChord, play a song that sends a cover and a video URL on `youtu.be`. The wallpaper should switch after the download finishes.
7. Send a track with `url = ""`. The wallpaper should show the new cover.
8. Send a track with `https://example.com/video.mp4` as the video URL. The video URL should appear under **Rejected URLs**, and the wallpaper should show the new cover.
9. Send a track with a broken video URL on `youtu.be`. The wallpaper should show the new cover.
10. Open an app so the wallpaper is hidden, wait, then return. Playback should resume. Lock and unlock the phone. Playback should resume.
11. If lock-screen use is offered, choose Home and lock screen, or set the lock screen separately in the phone's wallpaper settings.

`adb shell am broadcast` can send this broadcast because the receiver has no permission. Example:

```bash
adb shell am broadcast -a com.example.TRACK -p com.example.wallpaper \
  --es url "https://youtu.be/example.mp4" \
  --es cover "https://youtu.be/example.jpg"
```

## Behavior details

- Downloads go directly to app-private storage. No storage permission is needed.
- Only HTTPS URLs on the allowed domains are accepted. Redirects to HTTP or to a domain that is not allowed are rejected. The sample video is H.264 MP4; ExoPlayer also supports formats your phone's decoder supports.
- Direct video files are cached by a SHA-256 hash of the URL. HLS playlists are not cached as one file; ExoPlayer caches their segments in a separate 150 MB cache.
- Maximum download sizes: cover 20 MB, video 200 MB. Connect timeout is 10 seconds. Read timeout is 15 seconds.
- A cover is required for each update. If the `cover` extra is missing, is rejected, or cannot be downloaded, the previous wallpaper is kept and the app shows an error.
- Covers must decode as an image. Direct videos must contain at least one track according to `MediaExtractor` before they are committed.
- Each committed update increments a version number. Wallpaper engines watch that number and reload only when the active track changes.
- The cover is drawn with OpenGL ES on the same EGL surface as the video texture. This avoids the common failure where a cover drawn with `SurfaceHolder.lockCanvas` does not appear after video has used the surface.
- Home screen, lock screen and preview have separate wallpaper engines. Each engine creates its own player and renderer.
- WorkManager downloads run as expedited work where Android allows it. Battery saver or vendor power management can delay them.

## What depends on the phone

- **Lock screen:** Only phones whose launcher/system allows third-party live wallpapers on the lock screen can show this there. On many phones the option is **Home and lock screen** in the wallpaper picker or in the lock-screen settings. Some phones allow it only on the home screen. The app cannot change this.
- **Video codecs:** ExoPlayer uses the phone's hardware/software decoders. H.264 MP4 works on almost all phones. H.265, VP9 or AV1 may fail on older phones; the wallpaper then shows the cover.
- **HLS:** Works where the phone supports Media3 HLS playback and the stream codec. The playlist, every segment and every redirect must be HTTPS on an allowed domain.
- **Background work:** Battery optimization and vendor power settings can delay the download after a broadcast.

## Troubleshooting

| Symptom | Check |
| --- | --- |
| BitChord sends a track, app stays on "Waiting" | BitChord sent an implicit broadcast. Add `setPackage("com.example.wallpaper")` or use an explicit component. Check that extras are strings named `url` and `cover`. |
| Diagnostics shows a rejected URL | The URL is not HTTPS, or its host is not `youtu.be`, or a redirect left `youtu.be` or used HTTP. Add the host to `MediaUrl.ALLOWED_HOSTS` if BitChord uses it. |
| Status says "Preparing the update" and never finishes | WorkManager is blocked by battery optimization or vendor limits. Disable battery optimization for this app, allow background activity, and send the track again. |
| Diagnostics says cover download failed | The cover URL is not HTTPS, returned an error, timed out, was too large, or did not decode as an image. The previous wallpaper was kept. |
| Video fails and cover shows | The video URL was rejected, returned an error, was not a direct video file (for example a YouTube page), was too large, failed format validation, or ExoPlayer could not decode it. Read **Last error** in diagnostics. |
| Cover does not appear after a video error | Check that the GPU supports OpenGL ES 2. Report the **Last error** text. |
| Works on home screen, not on lock screen | The phone or launcher does not allow third-party lock-screen live wallpapers, or lock screen was not set to Home and lock screen. No app can force this on every phone. |
| Button says no wallpaper picker opened | The phone hides the standard live wallpaper chooser. Open the phone wallpaper settings and choose Live Wallpaper > Music Video Wallpaper. |

Debug logs (optional): `adb logcat -s VideoWallpaper GlWallpaperRenderer TrackReceiver TrackUpdateScheduler`

## Known limits

- The project was compiled and unit-tested in a Linux environment, not installed on a physical phone or emulator. Live wallpaper playback, the OpenGL cover fallback, picker behavior and lock-screen behavior still need a check on the phone.
- The allowed domain list currently contains only `youtu.be`. A YouTube page link is not a direct video file, so a track with only such a link will show the cover.
- A video cached for a URL is reused for that URL. If the same URL later serves different content, clear the app cache or use a new URL.
