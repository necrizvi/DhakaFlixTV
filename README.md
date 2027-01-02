# DhakaFlixTV

**Android TV (leanback) browser + Media3/ExoPlayer streaming app** for the private DhakaFlix h5ai LAN portal. Kotlin, no Compose, no third-party UI libs — every screen is drawn programmatically.

- Package: `com.dhakaflix.tv` · v1.21.1 (versionCode 36) · minSdk 21 / targetSdk 34
- Stack: Gradle 8.9 (Kotlin DSL) · AGP 8.5.2 · Kotlin 1.9.24 · Jsoup 1.18.1 · OkHttp 4.12 · Media3/ExoPlayer 1.3.1 (+HLS) · Coil 2.6.0 · kotlinx-coroutines 1.8.1

## What the app does

1. Fetches the custom home page (`http://172.16.50.4/` by default, configurable in Settings) and parses the navbar dropdowns + MOVIE COLLECTION grid into categories (Movies / TV Series / Games / Software / Movie Collection).
2. Every category is verified to be a private-LAN h5ai directory; non-LAN links (YouTube etc.) are hidden.
3. Directory pages are parsed from h5ai's server-rendered `#fallback` table (no JS needed): folder / file / parent rows, absolute-path hrefs resolved against the current page, percent-encoded special characters (heart symbols, brackets, dashes, spaces) preserved end-to-end. Every screen renders the SAME unified 5-column 2:3 poster-card grid (`MediaCards.kt`).
4. Card titles keep the raw folder name; a regex name parser (`Parsers.parseMovieName`) extracts year / quality (720p…) / source (NF, AMZN, DSNP, WEBRip…) / Dual-Audio for badges and the corner chip.
5. Posters: a folder's DIRECT first `.jpg` (else `.png`) becomes its thumbnail — strict direct-only rule, no recursion. NEW: season/episode folders without artwork of their own INHERIT the resolved poster of their parent series folder (cascading down season → episode levels). Zero-cache design: posters and listings are always re-fetched; Coil memory/disk caches are disabled app-wide (`FlixApp`).
6. Click behavior: video file → plays immediately with the WHOLE folder as its playlist (natural episode order: E2 before E10); folder with exactly one video → auto-play; wrapper folder chains drill down (max 3 levels) and STOP at the first multi-video folder, which opens with a MovieLinkBD-style detail header (poster, metadata pills, red Play Now, stream rows). Long-press OK stars favorites; ≥90 % watched earns the ✓ badge.
7. `PlayerActivity` is a Media3/ExoPlayer port of MovieLinkTV's player: OK=toggle OSD, LEFT/RIGHT silent 10 s seek with auto-fading badge, double-tap cumulative seek, BACK=hide OSD/exit, MENU=toggle OSD, media REW/FF keys seek, media NEXT/PREV keys (and the NEW visible Prev/Next OSD buttons) switch episodes, when an episode ends the next auto-starts. Aspect Fit/Fill/Zoom, audio/subtitle/quality chooser, bounded recovery ladder (3 attempts in a 20 s budget, 12 s buffering watchdog, 2 s rewind on resume), NetGuard connectivity watcher auto-resumes when the network returns — the activity never force-closes.
8. Network resilience: tighter connect (10 s) than read (25 s) timeouts, a 45 s whole-call cap, and automatic retry with linear backoff (0.4 s / 1.2 s) for transient failures and 5xx — never for permanent 4xx — so a flaky BDIX NAS heals itself without freezing the UI thread; every response body is hard-capped at 8 MB.

## Repository layout

```
build.gradle.kts / settings.gradle.kts      root Gradle (Aliyun mirrors first: public repos rate-limited the build box)
gradlew, gradlew.bat, gradle/wrapper/       Gradle 8.9 wrapper
app/build.gradle.kts                        signing (secrets via gradle.properties/env only), R8 shrinking, ARM-only abiFilters
signing/dhakaflix.keystore                  release keystore (NO passwords committed; see restore-binaries.sh note)
app/proguard-rules.pro                      keeps Media3/Jsoup/Coil/OkHttp/coroutines (reflection safety)
app/src/main/AndroidManifest.xml            leanback launcher + fullscreen player activity
app/src/main/java/com/dhakaflix/tv/
  FlixApp.kt                                crash-to-file handler, zero-cache Coil loader
  MainActivity.kt                           HOME/BROWSER/SETTINGS router, nav stack with focus + inherited-poster restore
  PlayerActivity.kt                         the entire Media3 player (playlist, Prev/Next, recovery ladder, track picker)
  data/                                     Settings (prefs), Repo (HTTP + retry/backoff, 8 MB page cap), Parsers (h5ai/name/playlist/poster logic),
                                            Connectivity (NetGuard offline watcher), Library (favorites/watched/resume)
  ui/                                       HomeScreen, BrowserScreen, SettingsScreen, MediaCards (card+adapter+placeholder glyphs),
                                            PosterLoader (bounded pool, tag safety, parent-poster inheritance)
  util/Ui.kt                                dp helpers, crimson focus pill, focus scaling
app/src/test/java/com/dhakaflix/tv/ParserTest.kt   unit tests against the captured fixtures
app/src/test/resources/fixtures/            real h5ai/home HTML snapshots (home, english_movies, year_2026, movie_folder,
                                            season_folder, dropdown_no_href)
restore-binaries.sh                         see below
```

## Binary files / `.b64` mirrors

The GitHub MCP text-upload channel cannot carry real binary blobs, so the three binaries that cannot be rebuilt are committed as base64 mirrors plus `restore-binaries.sh`:

| Original | Mirror | Restored by |
|---|---|---|
| `signing/dhakaflix.keystore` | `binaries/dhakaflix.keystore.b64` | script |
| `app/src/main/res/drawable/banner.png` | `binaries/banner.png.b64` | script |
| `app/src/main/res/mipmap-xxxhdpi/ic_launcher.png` | `binaries/ic_launcher.png.b64` | script |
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

- The anchor selectors in `Parsers.parseHomePage` are written as plain `a` (NOT attribute-filtered anchors) on purpose: the text-only upload channel eats certain bracket-letter sequences inside attribute selectors, which once produced invalid Jsoup queries and a startup crash ("App keeps stopping"). Plain anchors are byte-safe and behave identically because href-less links are dropped by the candidate filter. `ParserTest.homeParseSkipsHreflessAnchorsInsteadOfCrashing` locks this in.
- Aliyun Maven mirrors are listed first in `settings.gradle.kts` because Maven Central / Gradle Plugin Portal rate-limited the sandbox build IP (HTTP 429).
- All uploaded text files are LF-normalized in the repo (the original zip used CRLF).
