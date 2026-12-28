# DhakaFlixTV — MovieLinkBD Redesign Build Info

**Build:** `DhakaFlixTV-redesign-debug.apk` (debug, signed with debug key)
**Version:** 1.15.7 (versionCode 32), applicationId `com.dhakaflix.tv`
**Targets:** Android TV, minSdk 21 / targetSdk 34, ABI armeabi-v7a + arm64-v8a (LibVLC 3.6.5)
**SHA-256:** `e8bfee06625526bdac1eb4608f41c3ee49dac59be4d1e7474ad451ba884cf1ac`
**Status:** `./gradlew assembleDebug` and `testDebugUnitTest` both pass.

The compiled APK is delivered alongside this repository (repository-side
upload of the ~48 MB binary is skipped; the file is provided directly in the
delivery package).

## MovieLinkBD design system (com.mlbd.tv parity)

| Token | Value | Used for |
|---|---|---|
| BG | #0B0D12 | app background |
| Surface | #141821 | cards / pills / dialogs |
| Focused surface | #1C2230 | focused / active states |
| Red accent | #E50914 | brand mark, focus rings, Play Now, progress bars |
| Gold badge | #F5C518 | year / quality / Folder badges, metadata pills |
| Primary text | #F3F5F8 | titles |
| Secondary text | #9AA4B2 | subtitles, breadcrumb, counts |
| Hairline | #232A38 | unfocused strokes, dividers |

All D-pad focusables: 1.05x scale + 3dp crimson ring. No focus traps.

## Redesigned files (data layer untouched)

- `util/Ui.kt` — design tokens + focus treatments (single source of truth)
- `ui/MediaCards.kt` — 2:3 poster card, 10dp corners, scrim + title overlay, gold badges, red resume edge
- `ui/HomeScreen.kt` — brand header, nav pills, category pill strip, horizontal rails (Continue Watching / Favorites / Server Categories)
- `ui/BrowserScreen.kt` — 5-column grid + MovieLinkBD detail header (big poster, metadata pills, red Play Now, dark Favorite, item_stream rows)
- `ui/SettingsScreen.kt` — dialog_server.xml-style dark card settings
- `MainActivity.kt` — background token + rail callback wiring
- `res/values/colors.xml`, `res/values/styles.xml` — token resources

Untouched: `Repo.kt`, `Parsers.kt`, `Library.kt`, `Settings.kt`,
`PosterLoader.kt`, `PlayerActivity.kt` (LibVLC playback).
