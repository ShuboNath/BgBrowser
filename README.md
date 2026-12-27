# BG Browser

A small Android browser that keeps media playing with the screen off and can save some videos. Built for a Huawei Nova 7 (Android 10 based, no Google Play services).

## Contents
[Features](#features) · [Build](#build-and-install) · [Layout](#project-layout) · [Architecture](#architecture) · [Data](#stored-data) · [Security](#security-and-privacy) · [Changing things](#how-to-change-things) · [Limits](#known-limits) · [Debugging](#troubleshooting)

## Features
- WebView browser with tabs, back/forward, reload, search (DuckDuckGo) and full-screen video
- Background and screen-off playback with a play/pause notification
- Ad and malware domain blocking (switchable), light and dark themes
- Video download: ordinary files (MP4, WebM, M4V) and unprotected HLS/DASH streams
- Preview, custom file name, live download list
- Press-and-hold menu: open in new tab, copy address, download

## Build and install
| Item | Value |
|---|---|
| Language | Kotlin 1.9.24, views built in code (no XML layouts, no AndroidX UI) |
| Build tools | Gradle 8.9, Android Gradle Plugin 8.7.3, JDK 17 |
| SDK | min 26, target 29, compile 35 |
| CPU | `arm64-v8a` only |
| Package / version | `com.example.bgbrowser` / 1.1 (code 1) |

**GitHub:** `.github/workflows/build.yml` runs `gradle assembleDebug` on every push and uploads the `BgBrowser-apk` artifact.

**Local:** open the folder in Android Studio and choose Build APK.

A debug APK built on a fresh GitHub runner is normally signed with a new key, so Android may refuse to update the installed app. Uninstalling erases tabs, sign-ins and the download list. To avoid this, add a fixed signing key (keep it in GitHub Secrets, never in the repo).

**Huawei:** Settings → Battery → App launch → BG Browser → Manage manually → enable all three.

### Dependencies
- `dev.ffmpegkit-maintained:ffmpeg-kit-https:8.1.7`: community fork of the retired FFmpegKit. The `https` variant is required; the `full` build we tried could not open HTTPS. This is third-party native code and most of the APK size.
- `com.arthenica:smart-exception-java:0.2.1`: needed by FFmpegKit at runtime (not the `java9` artifact).

## Project layout
```
app/src/main/
  AndroidManifest.xml
  assets/blocklist.txt          StevenBlack hosts, domains only (snapshot, MIT licence)
  java/com/example/bgbrowser/
    MainActivity.kt             browser, tabs, blocking, downloads, settings
    Downloads.kt                stream job records and Downloads panel
    PlayService.kt              foreground service, wake lock, media session
    Ui.kt                       colours, helpers, bottom sheet
  res/drawable/                 vector icons, launcher foreground/background
  res/mipmap-anydpi-v26/        adaptive launcher icon
  res/values/colors.xml         deep_blue
```

## Architecture
### MainActivity.kt
| Part | Role |
|---|---|
| `BackgroundWebView` | Always reports itself visible so pages keep playing |
| `onCreate` | Builds the UI; local functions `applyTheme`, `showSettings`, `show`, `newTab`, `closeTab`, `showTabs` |
| `newTab` | WebView settings, press-and-hold menu, `WebViewClient`, `WebChromeClient` |
| `shouldInterceptRequest` | Blocks listed domains and records media addresses per tab in `seen` |
| `isBlocked` | Matches a host and its parent domains against `blocked` |
| `isStream`, `isMediaUrl` | Regex detection (`streamExt`, `streamHint`, `mediaExt`, `dashMark`) |
| `isYouTube` | Excludes YouTube from downloading (its terms do not allow it) |
| `findVideos` | Picks the main `<video>` with JavaScript, adds `seen` entries |
| `downloadScreen` | URL box, preview, choices |
| `download` | Asks for a name (tab title by default), then `downloadFile` or `downloadStream` |
| `downloadFile` | Android `DownloadManager` into `Movies/BG Browser Movies` |
| `downloadStream` | FFmpeg copies the stream to app storage; `publish` moves it through MediaStore |
| `saveSession` | Saves tab addresses and current tab; restored tabs load when first shown |
| `idleCheck` | In the background, after two idle checks 30 s apart, pauses WebViews and stops the service |
| `showLastCrash`, `report` | Shows the previous crash or an interrupted conversion |

`button()` is left over from the old toolbar and can be removed.

### Downloads.kt
`Jobs` keeps one JSON record per stream (`time`, `status`, `detail`, `uri`). `running` maps file name to FFmpeg session for cancelling; `duration` is read from FFmpeg's log to compute percentages. A record marked Downloading with no running session is shown as stopped. `showDownloadList` merges these with `DownloadManager` rows and refreshes every second.

### PlayService.kt
Holds a partial wake lock and a media-style notification. The static `toggle` callback pauses or plays the first media element of the current tab.

### Flow of a download
Tap ⬇ → `findVideos` → `downloadScreen` → preview → Download → name → file or stream path → Downloads panel.

## Stored data
| Where | Keys / content |
|---|---|
| Preferences `ui` | `dark`, `adblock`, `tabs`, `current`, `streams`, `crash`, `converting` |
| Preferences `jobs` | Stream records keyed by file name |
| WebView storage | Cookies, site storage, cache |
| `Movies/BG Browser Movies` | Saved videos (stay after uninstall) |
| App's `Movies` folder | Temporary stream files |

Permissions: `INTERNET`, `WAKE_LOCK`, `FOREGROUND_SERVICE`.

## Security and privacy
- HTTPS only in the browser; `http` links are upgraded; mixed content blocked
- Third-party cookies, file/content access and geolocation disabled; backups off
- FFmpeg arguments are passed separately, CR/LF is stripped from headers, and protocols are limited to `https,tls,tcp,hls,crypto,data`
- FFmpeg may not verify TLS certificates as strictly as the WebView
- No analytics code in the app's own sources. Third-party libraries have not been audited
- **Clear browsing data** does not remove saved tabs or the download list

## How to change things
| Change | Where |
|---|---|
| Home page / search engine | `duckduckgo.com` in `MainActivity.kt` |
| Theme colours | `Ui.kt`, `res/values/colors.xml` |
| Icon | `res/drawable/ic_fg.xml`, `ic_bg.xml` |
| Update blocklist | Replace `assets/blocklist.txt`, one domain per line |
| Extra blocked domains | `listOf(...)` where `blocked` is loaded |
| Save folder | `downloadFile` and `publish` (both) |
| Idle timeout | `idleCheck` delay and check count |

Raising `targetSdk` above 29 needs work on storage, foreground-service permissions and notification permission.

## Known limits
- DRM-protected video cannot be saved. Some streams and embedded players are not detected
- DASH has no preview and may not work with this FFmpeg variant
- Streams cannot resume and need the app process to stay alive
- Quality choice exists only when a site exposes separate addresses
- Ads served from the same host as the video are not blocked
- Restored tabs lose history and playback position
- No automated tests

## Troubleshooting
| Symptom | Check |
|---|---|
| `NoClassDefFoundError ... smartexception` | `smart-exception-java` dependency |
| `https ... protocol not found` | FFmpeg variant must include HTTPS |
| Audio stops with screen off | Huawei App launch settings; site may pause itself |
| Page shows "Blocked" | Turn the blocker off or edit the list |
| App closes | Reopen for the error report, or use Logcat |
