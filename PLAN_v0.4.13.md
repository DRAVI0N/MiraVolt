# MiraVolt v0.4.13 (vc25) — Chowkidar FAIL fix round
Date: 2026-12-28. Base: 0.4.12 vc24, 189 tests.
Backup: ~/workspace/projects/miravolt/backup-pre-v0.4.13-src (before edits).
Package com.miravolt.app, no INTERNET, no option removed, English UI,
TESTKEY signed (MiraVolt_0.4.13.apk; own-key sign parent/user later,
password never asked). No GitHub push.

## FAIL bugs (probes first, all 4 failed on 0.4.12 logic)
1. Health range centre not contained: healthEstimate range +
   healthRangeText(points) clamped 110 while healthPercent clamps
   130. Probe: 3 sessions 3600mAh/+40% design7500 => centre 120%,
   range was 110-110%. Fix: all 4 bounds 130.
2. Used % fallback ok, mAh partial: periodStats fallback segment
   level-implied mAh missing. Probe: sane 75mAh -1% + missing
   counter -3% => 4.0% but 75mAh (implied 300). Fix: implied mAh
   joins split+total; capacity unknown + fallback => null, not
   partial; no counter evidence => still null.
3. chargingDetail missing-mid-counter: split mAh null despite sane
   counterGainedMah (1500). Fix: measured gain splits by segment
   level-% share (time share fallback), sums to gainedMah.
Minor: build.sh comment claimed v1+v2+v3; verify shows v1 false
(apksigner auto-skips v1 at minSdk 26). Comment corrected.
Observations (both safe, fixed + tested): sessionChargeMah gained<5%
sanity skipped (300mAh/+2% beat integrated 140) => sanity with
+-1% coarse allowance; NaN integrated returned NaN => finite guard.
Caller check: Monitor.finishSession passes prefs integrated float;
health only uses gained>=20 sessions, small-gain sanity cannot
break health, only stops absurd session mAh display/totals.

## Done when
- [x] Probes fail on 0.4.12, pass after fix; full tests 193 pass
- [x] Format audit 0 problems; manifest/res unchanged, only
      Logic.kt changed in main java (no option can disappear)
- [x] 0.4.13 vc25 everywhere, build.sh pipeline, TESTKEY APK in
      output/, Source ZIP + APKToolM ZIP (build/ entries 0,
      README_APKTOOLM.txt), CHANGELOG.md update
- [x] No GitHub push, no keystore password asked/saved
