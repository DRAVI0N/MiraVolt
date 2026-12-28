# MiraVolt v0.4.33 (vc45) — Home cards reorganize (user-approved preview)

Backup: `~/workspace/projects/miravolt/backup-pre-v0.4.33-src/`

## Approved layout
1. Hero full width: ring level % + state/temp/plugged chips +
   estimate + Time left screen on/off inside hero (charging:
   Time to full). Remaining card removed, its info + tap
   (History) moved into hero.
2. Two-column masonry (left/right columns, wrap-height cards,
   no stretch, no empty gaps):
   - Left: Current session, Battery health (compact),
     Overnight prediction.
   - Right: Drain, Die-by, Last 24 hours, Live (compact:
     current mA / power W / temperature), App usage.
   Reading pairs match approved rows: session | drain+die-by,
   health | last24+live, overnight | app usage.
3. Below, full width: Electric current graph, Battery
   temperature graph, Live details (all previous Live rows:
   heat chip+advice, charging watts/mA, Current, Power,
   Voltage, Temperature, Plugged in, Health (system),
   Technology, Charge remaining, Counter level).
4. Battery health compact: % + quality label, mAh of design,
   cycles + source; tap -> History where full health detail
   (healthCard compact=false) + big cycles card now live.
   Learning/unknown-design states shown honestly, tap still
   reaches full detail.
5. Live compact tap scrolls to Live details on same page.
   Drain tap -> History, Overnight tap -> Smart; all old tap
   destinations kept (Remaining/hero->History, Die-by->History,
   Last24->History, Session->Sessions, Temp->History,
   Electric->Sessions, Health->History, App usage->Usage).
6. Header full "MiraVolt" + scroll collapse/expand and
   notification %/h-first unchanged (0.4.32). Light/Dark/
   AMOLED + accent unchanged, Glass trial default off.
   No INTERNET, permissions unchanged. No info/option removed:
   drain since-unplug rates, screen-on since unplug, est.
   total screen-on, cycles partial/source notes all kept
   (cycles card moved Home -> History health section).

## Probable visual bugs (fix in plan)
- Card titles cut ("Current sess..."): Ui.cardTitle was
  maxLines=1 + ellipsize END at 18sp in half-width cards.
  Fix: title text weight 1, maxLines=2, no ellipsize — full
  name wraps to 2 lines, never cuts (all screens).
- labelValue in half cards: long value (screenSplit
  "6.7%/h • 2h 47m • 18.8% (1336 mAh)", drain est. labels)
  squeezes label, both ellipsize at 2 lines. Fix: new
  Ui.stackedLabelValue (label above, value below, wraps,
  no ellipsize) for half-width cards: session, drain,
  health compact, live compact, prediction, app usage.
- Last 24h Used/Charged halves at 28sp crowd half card;
  stacked Used/Charged rows instead; times row drops the
  redundant middle "Last 24h" (title says it), start/end kept.
- Health % + quality chip side by side overflows half card;
  chip under the % in compact card.
- Row-pair layout left empty space under shorter card
  (screenshot). Fix: single masonry container, two
  independent columns, cards wrap height, 12dp gaps only.
- Card shadow/press-pop clipping in columns: clipChildren/
  clipToPadding false on masonry row + both columns.
- Hero chips row (state/temp/plugged) unchanged from
  phone-checked 0.4.32; time-left halves are weight-1
  centered columns so long values wrap, not cut.
- Big session %/mAh may wrap in half card — allowed, no
  ellipsize on Ui.text.

## Done when
- [x] Layout order/packing/title/no-info-loss regression
      tests (V0433Test) + all previous tests pass.
- [x] Format % audit clean.
- [x] build.sh builds 0.4.33 vc45 TESTKEY apk, apksigner
      verify ok, dex/manifest checks, no INTERNET.
- [x] Deliverables in output/: APK, Source ZIP, APKToolM
      ZIP (build/ entries 0, README_APKTOOLM.txt), CHANGELOG.
- [x] Chowkidar verifies separately; phone proof pending.
