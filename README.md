# MiraVolt

Offline Android battery companion (Mira family, sibling of
[MiraHz](https://github.com/DRAVI0N/MiraHz)). Native Kotlin, single
module, no AndroidX, **no internet permission**, no account, no ads.

**No internet connection needed** — MiraVolt works fully offline.

**Download:** [MiraVolt 0.4.40 release](https://github.com/DRAVI0N/MiraVolt/releases/tag/v0.4.40)
(APK + Kotlin source ZIP + APKTool M smali source ZIP)

- Package `com.miravolt.app`
- Version **0.4.40** (versionCode 52), minSdk 26, targetSdk 35
- Optional read-only Shizuku extras (`dev.rikka.shizuku:api/provider:13.1.5`);
  the app works fully without Shizuku

## Features

- Live battery level, charging current, power and time-to-full
- Active and idle drain estimates, clearly labelled as estimates
- Charge sessions, charge cycles and battery health tracking
- Battery Passport, calendar heatmap and per-app estimated mAh
- Screen-time breakdown per app
- Smart charger checks, overnight prediction, vampire-app hints,
  die-by time with optional alert (default off)
- History, morning report, quiet hours and PDF export
- Rich notification with the Used line, home-screen widget
- Backup and restore (JSON/CSV); Animation Scale restore only
  applies when the needed permission already exists
- Light, Dark, AMOLED and System themes, accent colours including
  quick-picks `#ABFF19` and `#0042FF`, Dynamic colours (Android 12+)
- MiraHz-matching UI: floating header and dock with spill glow and
  top dash indicator, jelly switches, bottom-sheet dialogs, bento-grid Home,
  sorted Settings with one row per feature
- Premium animated background + liquid glass (v0.4.39, Glass
  trial on only, default off): slow accent blobs, glass cards/dock
- Real backdrop blur (v0.4.40, Glass on): captured + blurred
  backdrop behind cards/header/dock/pill, system window blur
  behind sheets; Used % reconciles to the level drop
- Save animation everywhere (v0.4.39): option sheets with accent
  border select and Save button text change, morph save button
  (pill shrinks to a circle, green tick only on real success,
  red X on error, red for destructive), pill toast with View

Honest numbers: estimates are labelled, and odd values reported by a
phone are shown as reported instead of being replaced with invented
clean numbers.

## Build

Canonical: Gradle 8.9 + AGP 8.7.3 + Kotlin 2.0.21
(`:app:assembleRelease`, `:app:testDebugUnitTest`). Needs Android SDK
platform 35. 374 unit tests pass in v0.4.40.

`build.sh` is an equivalent manual pipeline (aapt2 + kotlinc + d8 +
apksigner) used on the build VM. It expects JDK 17, kotlinc, SDK
platform 35 / build-tools 35 and the Shizuku AAR classes (tool paths
overridable via env vars). Release APKs are signed with the
developer's own key so updates install over the previous build.

Note: the bundled font files (`app/src/main/res/font/*.ttf`) are
binary and are included in the release source ZIPs.

## Layout

- `app/src/main/java/com/miravolt/app/Logic.kt` — pure calculations + parsers (unit tested)
- `SmartLogic.kt` — Smart features logic (unit tested): charger
  fingerprint/rating, overnight prediction, background drain ranking,
  60 vs 120 Hz compare, charge streak, cable verdict
- `Battery.kt` — live battery snapshot, design capacity
- `Store.kt` — settings, history/sessions JSON, backup/CSV
- `Monitor.kt` — foreground monitor service, receivers, alerts, widget
- `ShizukuSupport.kt` — optional Shizuku status/permission/UserService extras
- `Views.kt` — palette, ring, charts, UI helpers
- `MainActivity.kt` — all screens (floating header + dock)
- `CHANGELOG.md` — full version history

## v0.4.7 notes

MiraHz UI parity fix (audit M1–M30): dock/header geometry, jelly
switches, sliders, colour picker, Settings rows, shared bottom-sheet
style, themes and ripple. Fresh installs get Light theme, accent
`#ABFF19`, Dynamic off, effects on, vibration off; existing installs
keep their saved choices. No internet permission, no new permissions,
every existing option, setting and history kept.

Font: MiraSoft Rounded (regular/medium/semibold/bold), the only
app font since v0.4.9, same files as MiraHz. Font files live in
`app/src/main/res/font/`; OFL licence at
`app/src/main/assets/licenses/OFL-MiraSoft.txt`.
