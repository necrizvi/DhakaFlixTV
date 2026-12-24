# DhakaFlixTV

**Android TV (leanback) IPTV browser + VLC player** for the private DhakaFlix h5ai LAN portal. Kotlin, no Compose, no third-party UI libs — everything is drawn programmatically.

- Package: `com.dhakaflix.tv` · v1.15.7 (versionCode 32) · minSdk 21 / targetSdk 34
- Stack: Gradle 8.9 (Kotlin DSL) · AGP 8.5.2 · Kotlin 1.9.24 · Jsoup 1.18.1 · OkHttp 4.12 · LibVLC 3.6.5 · Coil 2.6.0 · kotlinx-coroutines 1.8.1

## What the app does

1. Fetches the custom home page (`http://172.16.50.4/` by default, configurable in Settings) and parses the navbar dropdowns + MOVIE COLLECTION grid into categories (Movies / TV Series / Games / Software / Movie Collection).
2. Every category is verified to be a private-LAN h5ai directory; non-LAN links (YouTube etc.) are hidden.
3. Directory pages are parsed from h5ai's server-rendered `#fallback` table (no JS needed). Every screen renders the SAME unified 5-column 2:3 poster-card grid (`MediaCards.kt`).
4. Card titles keep the raw folder name; a regex name parser (`Parsers.parseMovieName`) extracts year / quality (720p…) / source (NF, AMZN, DSNP, WEBRip…) / [Dual Audio] for badges and the corner chip.
5. Posters: a folder's DIRECT first `.jpg` (else `.png`) becomes its thumbnail — strict direct-only rule, no recursion. Zero-cache design: posters and listings are always re-fetched; Coil memory/disk caches are disabled app-wide (`FlixApp`).
6. Click behavior: video file → play; folder with exactly one video → auto-play; wrapper folder chains drill down (max 3); otherwise open. Long-press OK stars favorites (green ✓ Watched badge at >=90 % progress).
7. `PlayerActivity` is a full VLC-for-TV player: OK=play/pause, D-pad seek with cumulative +00:10 badge, Up/Down volume, interactive seek bar, screen lock, aspect modes (SAR-aware, no-crop), rotation, audio/subtitle track picker with delays, equalizer presets, volume boost to 200 %, sleep timer (incl. end-of-video), repeat/loop/auto-next, per-video resume, frame step, jump-to-time, media info, HW-decode with SW fallback.

## Repository layout

```
build.gradle.kts / settings.gradle.kts      root Gradle (Aliyun mirrors first: public repos rate-limited the build box)
gradlew, gradlew.bat, gradle/wrapper/       Gradle 8.9 wrapper
app/build.gradle.kts                        signing (secrets via gradle.properties/env only), R8 shrinking, ARM-only abiFilters
dhakaflix.keystore → signing/               release keystore (NO passwords committed; see restore-binaries.sh note)
app/proguard-rules.pro                      keeps LibVLC/Jsoup/Coil/OkHttp (JNI + reflection)
app/src/main/AndroidManifest.xml            leanback launcher + fullscreen player activity
app/src/main/java/com/dhakaflix/tv/
  FlixApp.kt                                crash-to-file handler, zero-cache Coil loader
  MainActivity.kt                           HOME/BROWSER/SETTINGS router, nav stack with focus restore
  PlayerActivity.kt                         the entire VLC player (~1900 lines)
  data/                                     Settings (prefs), Repo (HTTP, 8 MB page cap), Parsers (h5ai/name parsing), Library (favorites/watched/resume)
  ui/                                       HomeScreen, BrowserScreen, SettingsScreen, MediaCards (card+adapter+placeholder glyphs), PosterLoader (bounded pool, tag safety)
  util/Ui.kt                                dp, amber focus pill, hover/focus scaling
app/src/test/java/com/dhakaflix/tv/ParserTest.kt   unit tests against the captured fixtures
app/src/test/resources/fixtures/            real h5ai/home HTML snapshots (home, english_movies, year_2026, movie_folder)
restore-binaries.sh                         see below
```

## Binary files / `.b64` mirrors

The GitHub MCP text-upload channel cannot carry real binary blobs, so the three binaries that cannot be rebuilt are committed as base64 mirrors plus `restore-binaries.sh`:

| Original | Mirror | Restored by |
|---|---|---|
| `signing/dhakaflix.keystore` | `signing/dhakaflix.keystore.b64` | script |
| `app/src/main/res/drawable/banner.png` | `…/banner.png.b64` | script |
| `app/src/main/res/mipmap-xxxhdpi/ic_launcher.png` | `…/ic_launcher.png.b64` | script |
| `gradle/wrapper/gradle-wrapper.jar` | — (canonical Gradle 8.9 artifact) | script fetches from gradle/gradle v8.9.0 |

```bash
bash restore-binaries.sh      # run in the repo root after cloning; verifies sizes
```

## Building

```bash
bash restore-binaries.sh
# signing secrets (gitignored gradle.properties or environment):
#   DF_STORE_PASS / DF_KEY_ALIAS / DF_KEY_PASS  (keystore has NO passwords stored here)
./gradlew :app:assembleDebug
./gradlew :app:testReleaseUnitTest          # ParserTest against the fixtures
./gradlew :app:assembleRelease              # R8-minified, signed release
```

## Notes

- `PlayerActivity.kt` line ~1538 contains a pre-existing typo in the source zip: `menuItemsenuSelection.coerceAtMost(...)` (should be `menuItems[menuSelection.coerceAtMost(...)]`). It is committed verbatim; fix before the next build.
- Aliyun Maven mirrors are listed first in `settings.gradle.kts` because Maven Central / Gradle Plugin Portal rate-limited the sandbox build IP (HTTP 429).
- All uploaded text files are LF-normalized in the repo (the original zip used CRLF); content is otherwise identical to the source zip.
