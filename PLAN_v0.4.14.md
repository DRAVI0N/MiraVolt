# MiraVolt v0.4.14 (vc26) — Chowkidar FAIL fix round 2
Date: 2026-12-28. Base: 0.4.13 vc25, 193 tests.
Backup: ~/workspace/projects/miravolt/backup-pre-v0.4.14-src (before edits).
Package com.miravolt.app, no INTERNET, no option removed, English UI,
TESTKEY signed (MiraVolt_0.4.14.apk; own-key sign parent/user later,
password never asked). No GitHub push.

## FAIL: glitch guard off when capacity/design unknown (0)
- periodStats cap0: counter 6000->4000->3925, level 80->79->78
  read Used 2.0% (2075 mAh); known capacity gives 150 mAh.
  Stuck counter cap0 read 4.0% (85 mAh) vs 300 known.
- chargingDetail design0: glitch direct gain 6000/+20% with
  missing mid counter read gained 6000 split 3000/3000; known
  reads null. Glitch segment +2000/+1% then +75 read 2075 vs 150.
Cause: guard + stuck check only ran when capacity in 500..20000;
unknown capacity accepted every counter delta unguarded.

## Fix
- Derive guard reference from counter/level (segment start,
  like dischargePeriods v0.4.12) when capacity unknown; no
  derivable reference = segment falls back to level %, never
  counts unguarded. Fallback mAh with unknown capacity stays
  honest null (existing v0.4.13 pair rule), not partial.
- chargingDetail: same segment reference; direct counter gain
  guarded by earliest derived reference, else absolute implied
  capacity 500..20000 with +-1% coarse allowance; stuck direct
  gain rejected; non-finite rejected. Fallback segment with
  design unknown + no sane direct gain = gained/split null,
  not a partial sum.
- Observation: partial sane 600/+10 + missing +10, degraded
  direct gain 1200: split summed 1350 (design-implied fallback)
  vs gained 1200. Split now rescales to the sane measured
  direct gain, pair-consistent.

## Done when
- [x] Probes fail on 0.4.13, pass after fix; full tests pass
      (193 old + new, no regression: health range, Used pair,
      screenshot paths untouched)
- [x] Format audit 0 problems; only Logic.kt changed in main
- [x] 0.4.14 vc26 everywhere, build.sh pipeline, TESTKEY APK in
      output/, Source ZIP + APKToolM ZIP (build/ entries 0,
      README_APKTOOLM.txt), CHANGELOG.md update
- [x] No GitHub push, no keystore password asked/saved
