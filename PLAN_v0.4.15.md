# MiraVolt v0.4.15 (vc27) — Chowkidar 3-hole fix
Date: 2026-12-28. Base: 0.4.14 vc26, 196 tests.
Backup: ~/workspace/projects/miravolt/backup-pre-v0.4.15-src.
Package com.miravolt.app, no INTERNET, no option removed, English UI,
TESTKEY signed (MiraVolt_0.4.15.apk; own-key sign later, password
never asked). No GitHub push.

## Holes (0.4.14 Chowkidar FAIL)
1. Flat history charging split: flat counter segments (0 mAh)
   counted as counter evidence, so gained 1500 mAh (direct)
   showed screen on/off 0/0 instead of splitting the gain.
2. Capacity unknown Used pair: flat level + sane counter drop
   75 mAh read "0.0% (75 mAh)" — % came from level only while
   mAh came from counter. Pair must agree.
3. Partial segment sum became gained: history covering half
   the session (segment level gain << session gained %) summed
   to the gained total instead of honest null.

## Fix
- chargingDetail: segment sum is the gained total only when
  segment level gain covers session gained % (+-1% coarse).
  Otherwise gained/split honest null unless a sane direct
  gain covers the session; direct gain with partial coverage
  keeps gained but split null (missing half screen state
  unknown). Zero-sum segments do not block splitting a sane
  direct gain by level-%/time share.
- periodStats: capacity unknown, sane counter segments add
  counter-implied % (delta / derived counter-level reference)
  so % pairs with mAh; fallback segments keep level %.

## Done when
- [x] Probes fail on 0.4.14, pass after; full tests pass
- [x] Format audit 0; Chowkidar independent verify PASS
- [x] 0.4.15 vc27 everywhere, TESTKEY APK + Source ZIP +
      APKToolM ZIP (build/ 0, README), CHANGELOG update

## Outcome
0.4.15 Chowkidar FAIL (2 new holes: stale opposite-state sample
poisoned periodReference; fallback split invented on partial
coverage with missing counter). Fixed in 0.4.16 vc28, V0416Test
probes failed on 0.4.15 first, 201 tests pass. 0.4.15 files in
output/ are superseded, do not deliver.
0.4.16 Chowkidar round2 FAIL (directReference stale poison +
own-first glitch reference). Fixed 0.4.17 vc29 robust vote,
V0417Test, 203 tests. 0.4.16 files superseded too.
