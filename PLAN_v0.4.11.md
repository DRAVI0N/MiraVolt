# MiraVolt v0.4.11 (vc23) — Audit + Fix Plan
Date: 2026-12-27. Base: src at 0.4.10 (dock nav), output 0.4.10 NOT overwritten.
Package com.miravolt.app, no INTERNET, optional read-only Shizuku, MiraHz-exact UI,
MiraSoft font, no option removed, in-app English, testkey signed
(MiraVolt_0.4.11.apk; own-key sign by parent later, password never asked).
Backup: ~/workspace/projects/miravolt/backup-pre-v0.4.11-src (before any edit).

Skills read: android_battery_estimation, android_kotlin_app, ui_ux_pro_design,
superpowers_dev_workflow, karpathy_coding_rules, systematic_debugging,
android_anr_audit_and_fix, android_android_permissions_security,
android_android_intent_security, android_edge_to_edge.
Edge-to-edge Compose part SKIPPED: MiraVolt is a Views app (no Compose,
no Scaffold/enableEdgeToEdge); only the Views-applicable checks apply
(system-bar/IME insets, windowSoftInputMode, dock/header not covered).

## Probable bugs to check first (before building)
1. Format-string crash class (Passport history) in any receiver the audit tool misses.
2. Main-thread file IO / ANR (history reload on refresh/notification/widget paths).
3. Backup allowlist missing a later-added option, or transient state exported.
4. Health/drain: counter glitch guard not shared on some path, single suspect
   session setting health, missing bounds, unweighted pick, confidence label wrong.
5. UI parity drift vs MiraHz (dock glow/font/switch/slider/sheet), option lost vs 0.4.10.
6. Manifest: exported component / PendingIntent mutability / permission creep.
7. Rotation/process-death draft loss; bad import overwriting good data.

## Done when
- [x] Audit: crash paths, format audit tool run + gaps checked
- [x] Audit: main-thread IO/ANR (thread proven per candidate)
- [x] Audit: backup keys inventory vs allowlist, transient separated
- [x] Audit: health/drain numbers (glitch guard shared, suspect, bounds, weighted, confidence)
- [x] Audit: UI parity MiraHz (dock glow/font/switch/slider/sheet)
- [x] Audit: manifest permissions/exported/PendingIntent
- [x] Audit: options inventory diff vs 0.4.10 (none missing)
- [x] Audit: rotation/draft, bad import
- [x] Every real bug: failing test/probe first, smallest fix, severity+file listed
- [x] Safe improvements only, no invented feature
- [x] Version 0.4.11 vc23 everywhere (build.sh, build.gradle)
- [x] Manual pipeline build.sh succeeds, tests run, format audit passes
- [x] Badging/permissions verified (no INTERNET), dex has manifest-first classes
- [x] Source ZIP + APKToolM ZIP (build/ entries 0, README_APKTOOLM), changelog
- [x] output/MiraVolt_0.4.11.apk + ZIPs; 0.4.10 files untouched; no GitHub push
- [x] Report: bugs found/fixed, improvements, test count, sizes, phone-pending list
