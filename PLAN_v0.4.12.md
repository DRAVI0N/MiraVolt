# MiraVolt v0.4.12 (vc24) — Deep re-audit plan (ek aur bar check)
Date: 2026-12-27. Base: 0.4.11 vc23, 179 tests. User: "Accha ek aur bar check kara".
Audit first; bug mile to fix 0.4.12, na mile to fake version nahi.
Package com.miravolt.app, no INTERNET, optional read-only Shizuku, MiraSoft,
MiraHz UI parity, no option removed, English UI, TESTKEY signed
(MiraVolt_0.4.12.apk; own-key sign parent/user later, password never asked).
Backup: ~/workspace/projects/miravolt/backup-pre-v0.4.12-audit-src (before edits).
Skills read: android_battery_estimation, android_kotlin_app, ui_ux_pro_design.
Chowkidar = parent spawns separately; this builder stops at build+report.

## Probable bugs (one by one, check before building)
1. Screenshot regression incomplete: small top-up charge (1% jump, no charging
   sample) after stored period start -> stale Used period still spans charge.
2. Period validation false-reset: level jump 2%+ without charging (calibration/
   reboot) resets a valid period; or opposite-state sample = brief plug blip.
3. Screen split: drain fraction vs time fraction mismatch on short/long gaps,
   charging segment time in denominator, screen state of segment end vs start.
4. Counter-glitch guard: tolerance edge inclusive/exclusive, flat level sane
   counter rounded away, guard missing on a remaining path (health discharge,
   charging detail, session mAh, widget, passport, smart logic).
5. Health: same physical session counted as 2 sources (charge+discharge overlap)
   -> false Verified; suspect/bounds edge (60/110/30/130 exact), weighted median
   ties/zero weight, single-source Learning leak, voltage check whole-volts.
6. Backup: prefs key inventory vs 56-key allowlist drift, type coercion
   (int/long/float/bool/string), zero/cleared round-trip, unknown key, bad/oversize
   file, out-of-range value (accent/theme/capacity NaN) crashing after restore,
   transient key exported, sessions/samples unbounded/corrupt row wiping good data.
7. Format audit gaps: unescaped % in any format receiver/concatenation/strings.xml,
   locale decimal, NaN/Infinity/negative-zero display.
8. Main-thread IO: onCreate/refresh/notification/widget/receiver loading history
   or prefs files; whole-history rewrite per sample; unbounded history growth.
9. Options inventory diff vs 0.4.11: any setting/screen lost in fix.
10. Permissions/manifest: INTERNET creep, exported, PendingIntent mutability.
11. Shizuku: command allowlist not read-only / shell injection via package name.
12. UI parity: dock glow values, MiraSoft everywhere (no Typeface.DEFAULT leak),
    48dp targets, Light/Dark/AMOLED leaks, slider Option 4, jelly switch.
13. Crash paths: null/empty history, design capacity 0, division by zero,
    rotation/process-death draft loss, bad import overwriting good data,
    launch order (content view before window bars), R class in dex.

## Done when
- [x] Probes written first; each claimed bug fails on 0.4.11 logic, passes after fix
- [x] Screenshot exact regression + counter boundaries + health + backup probes run
- [x] Format audit, main-thread IO scan, options diff, manifest/Shizuku/UI scans
- [x] Bug mile to: 0.4.12 vc24 everywhere, tests added, build.sh pipeline,
      MiraVolt_0.4.12.apk TESTKEY in output/, Source ZIP + APKToolM ZIP
      (build/ entries 0, README_APKTOOLM.txt), CHANGELOG.md update
- [x] Bug na mile to: audit evidence + tests run in report, no fake version
- [x] No GitHub push, no keystore password asked/saved
- [x] Report: bugs (severity/root/fix), test count, sizes, phone-pending, testkey clear
