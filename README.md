# Music Video Wallpaper

An Android live wallpaper app (`com.example.wallpaper`) that shows a muted, looping, center-cropped video from a music app. It updates when the music app sends a track broadcast. If the video URL is empty or playback fails, it shows the track cover instead.

## What the app does

- Receives `com.example.TRACK` with string extras `url` (video) and `cover` (image).
- Protects the receiver with the signature permission `com.example.permission.TRACK`.
- Requests that permission in its manifest. It is granted at install time only when the music app defines it and both apps are signed with the same key.
- Downloads and saves the cover and video before switching the wallpaper, so a half-downloaded track never replaces the current one.
- Uses WorkManager for downloads. A new broadcast replaces an old download that is still running.
- Caches up to 5 videos and 200 MB of video files. The active video is never evicted.
- Plays with Media3 ExoPlayer: volume 0, audio track disabled, repeat one, scale to fit with cropping.
- Pauses when the wallpaper is not visible. Releases the player when the surface is destroyed.
- Shows the cover when `url` is empty, when the video download fails, when the cached file is missing, or when ExoPlayer reports a playback error.
- Has a button that opens the system live wallpaper picker. If that picker is missing, it opens this wallpaper's preview directly.
- Supports the lock screen on phones that allow a third-party live wallpaper there. The system hosts the wallpaper, so no extra lock-screen code is needed. The wallpaper picker or the phone's lock-screen settings decide whether a lock-screen copy is possible.

## Requirements

- Android Studio with Android SDK Platform 36 and Build-Tools 36.1.0, or the same SDK packages through the command line.
- JDK 17.
- Android 8.0 (API 26) or newer on the phone.
- The music app must be changed to send an explicit (package-targeted) broadcast. The manifest receiver needs this on Android 8+.

The project uses:

| Part | Version |
| --- | --- |
| Gradle | 8.13 |
| Android Gradle Plugin | 8.13.2 |
| Kotlin | 2.2.21 |
| compileSdk / targetSdk | 36 |
| minSdk | 26 |
| Media3 ExoPlayer | 1.11.2 |
| WorkManager | 2.10.5 |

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
app/src/main/java/com/example/wallpaper/data/MediaDownloader.kt
app/src/main/java/com/example/wallpaper/data/TrackStateStore.kt
app/src/main/java/com/example/wallpaper/data/TrackUpdater.kt
app/src/main/java/com/example/wallpaper/data/VideoCache.kt
app/src/main/java/com/example/wallpaper/util/CenterCrop.kt
app/src/main/java/com/example/wallpaper/util/CoverBitmapLoader.kt
app/src/main/java/com/example/wallpaper/wallpaper/VideoWallpaperService.kt
app/src/test/java/com/example/wallpaper/data/MediaDownloaderTest.kt
app/src/test/java/com/example/wallpaper/data/VideoCacheTest.kt
app/src/test/java/com/example/wallpaper/util/CenterCropTest.kt
```

## Music app contract

### 1. Declare the permission in the music app

In the music app's `AndroidManifest.xml`:

```xml
<permission
    android:name="com.example.permission.TRACK"
    android:protectionLevel="signature" />

<uses-permission android:name="com.example.permission.TRACK" />
```

The wallpaper app already has the matching `<uses-permission>`. Do not declare the permission in the wallpaper app; let the music app define it.

### 2. Send the broadcast

```kotlin
val intent = Intent("com.example.TRACK").apply {
    // Required on Android 8+ so this manifest receiver gets the broadcast in the background.
    setPackage("com.example.wallpaper")
    putExtra("url", videoUrl)      // Use "" for cover only
    putExtra("cover", coverUrl)
}
sendBroadcast(intent, "com.example.permission.TRACK")
```

Use `setPackage("com.example.wallpaper")`, or an explicit component `ComponentName("com.example.wallpaper", "com.example.wallpaper.track.TrackReceiver")`. A plain implicit broadcast with only the action is dropped for manifest receivers on Android 8+ when the app targets API 26 or higher. The second argument to `sendBroadcast` checks that the receiver holds the permission; the wallpaper app does.

### 3. Sign both apps with one key

Signature permissions only work when the music app and wallpaper app have the same signing certificate.

- Fast local test: build both apps as debug on the same computer. Android Studio uses the same debug keystore for both, so the certificates match.
- Release: create one keystore and use it for both apps.

```bash
keytool -genkeypair -v -keystore keystore/music-wallpaper-release.jks \
  -alias music-wallpaper -keyalg RSA -keysize 2048 -validity 10000
```

Copy `keystore.properties.example` to `keystore.properties` and fill in the values. The file is ignored by git. `app/build.gradle.kts` reads it for the release signing config. Configure the music app with the same keystore and alias.

Check fingerprints before installing:

```bash
apksigner verify --print-certs app/build/outputs/apk/debug/app-debug.apk
```

Both apps must print the same certificate SHA-256 digest.

### 4. Install in the right order

1. Install the music app so the permission is defined.
2. Install the wallpaper app.
3. Open the wallpaper app. The card should say **Music app permission: granted**.
4. If it still says **not granted**, uninstall and reinstall the wallpaper app, or reinstall both. Signature permissions are checked when packages are scanned.

There is no permission pop-up. This is a signature permission, so Android grants or denies it at install time.

## Build and test steps

### Android Studio

1. Open the project folder in Android Studio.
2. Let Gradle sync and accept the SDK 36 install if asked.
3. Run **Build > Build Bundle(s) / APK(s) > Build APK(s)**.
4. Run the unit tests with the Gradle task `testDebugUnitTest` or from the terminal commands below.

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

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

For a release APK, add `keystore.properties` first, then run `./gradlew assembleRelease`. Without that file, the release APK is unsigned.

### Manual phone test

1. Open the wallpaper app. Confirm the permission row is green.
2. Tap **Open wallpaper picker** and pick **Music Video Wallpaper**.
3. On the preview, confirm the wallpaper is selected for Home screen, or Home and lock screen if the phone offers it.
4. In the music app, play a track. Send a real `cover` URL and a real MP4/WebM `url`.
5. Go to the home screen. The video should start, loop, stay silent, fill the screen, and crop at the edges instead of stretching.
6. Change tracks. The wallpaper should switch after the new files finish downloading and pass validation.
7. Send a track with `url = ""`. The wallpaper should show the new cover.
8. Send a track with a broken video URL. The wallpaper should show the new cover.
9. Open an app or the app drawer so the wallpaper is hidden, wait, then return. Playback should continue without an audio track.
10. Lock the phone and unlock it. Playback should resume.
11. If lock-screen use is offered, choose Home and lock screen, or set the lock screen separately in the phone's wallpaper settings.

`adb shell am broadcast` normally cannot send this broadcast because the `shell` user does not hold the app's signature permission. Use the music app for end-to-end tests. The app's own unit tests cover the downloader, cache rules, and crop math.

The unit tests use local loopback HTTP servers only. No phone or emulator is needed for them.

## Behavior details

- Downloads go directly to app-private storage. No storage permission is needed.
- Only `http` and `https` URLs are accepted. Cleartext HTTP is allowed because music apps often serve local media over HTTP.
- Direct video files are supported (for example MP4 or WebM). Playlist formats such as HLS (`.m3u8`) are not downloaded as a single file and are treated as a failed video.
- Maximum download sizes: cover 20 MB, video 200 MB. A larger file is rejected.
- Connect timeout is 10 seconds. Read timeout is 15 seconds.
- A cover is required for each update. If the `cover` extra is missing or cannot be downloaded, the previous wallpaper is kept and the app shows an error.
- The cover and video are validated before the active track changes. Covers must decode as an image. Videos must contain at least one track according to `MediaExtractor`.
- Each state change increments a version number. Wallpaper engines watch that number and reload only when the active track changes.
- The home screen, lock screen, and system preview have separate wallpaper engines. Each engine creates its own player.
- WorkManager downloads run as expedited work where Android allows it. If the phone delays background work (battery saver, vendor power management), the wallpaper updates when the download finishes.

## Troubleshooting

These are the common causes when the wallpaper does not react to the music app. The previous problem and phone model placeholders were not filled in, so check these in order.

| Symptom | Check |
| --- | --- |
| Permission row is red | Both apps are not signed with the same key, the music app does not declare the permission with `protectionLevel="signature"`, or the wallpaper app needs reinstalling after the music app. Compare certificate SHA-256 values. |
| Music app sends a track, wallpaper app stays on "Waiting for a track" | The music app sent an implicit broadcast. Add `setPackage("com.example.wallpaper")` or use an explicit component. Also check that the extras are named exactly `url` and `cover` and are strings. |
| Status says "Preparing the update" and never finishes | WorkManager is blocked by battery optimization or vendor background limits. Open the app once, disable battery optimization for the wallpaper app, allow autostart/background activity if the phone has that setting, and send the track again. |
| Status shows a cover download error | The cover URL returned an error, timed out, was too large, was not HTTP(S), or did not decode as an image. The previous wallpaper is still active. |
| Status says the video failed and the cover shows | The video URL returned an error, was not a direct video file, was too large, or failed format validation. Check the URL in a browser on the phone. |
| Video file was valid but the wallpaper shows the cover | ExoPlayer could not decode it on this phone. Try an H.264 MP4 with a normal phone aspect ratio. Check `adb logcat -s VideoWallpaper` for the playback error. |
| Works on the home screen, not on the lock screen | The phone or launcher does not allow third-party live wallpapers on the lock screen, or the lock screen was not set to Home and lock screen. No third-party app can force this on every phone. |
| UI shows an old cover after a track change | Pull the app to the foreground again or reopen it. The running wallpaper updates separately from the app screen. |
| Button says no wallpaper picker opened | The phone hides the standard live wallpaper chooser. Open the phone's wallpaper settings and choose Live Wallpaper > Music Video Wallpaper. |

Useful logs:

```bash
adb logcat -s VideoWallpaper TrackReceiver TrackUpdateScheduler
```

## Known limits

- The project was compiled and unit-tested in a Linux environment. It was not installed on a physical phone or emulator in that environment, so live wallpaper playback, picker behavior, and lock-screen behavior still need a check on the target phone.
- Lock-screen live wallpaper support is controlled by the phone software. The app supports every host that binds to it as a normal `WallpaperService`.
- A video cached for a URL is reused for that URL. If the same URL later serves different content, clear the app cache or use a new URL.
