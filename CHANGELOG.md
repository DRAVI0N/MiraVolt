# MiraVolt changelog

## v0.4.40 (2027-01-01) — Real backdrop blur + Used % fix
versionCode 52. No internet permission, no new permissions.
Every existing option, setting, info row and history kept.
374 unit tests pass (10 new V0440 blur/Used tests).
Own-key signed release APK.
Not phone-tested yet.

- Glass style now has REAL backdrop blur (user: transparent
  but no blur anywhere; wants lockscreen-card blur). The
  backdrop behind glass surfaces (animated background +
  scrolling content) is captured at 1/4 resolution and
  box-blurred at ~20dp sigma; cards, header, dock, app
  tiles, Service card and the pill toast each draw their
  own clipped slice of that blurred backdrop under the
  tint, so text scrolling behind the dock/header is blurred
  and unreadable, and the blur moves with the scroll.
  Sheets use the system cross-window blur (Android 12+)
  behind the sheet window; where the device has that
  disabled, sheets fall back to near-opaque instead of
  fake blur. Tint alpha lowered so the blur shows; text
  contrast stays >= 4.5:1 over the worst blob and over a
  pure white/black blurred backdrop. Motion OFF keeps a
  static blur; Glass OFF is the previous opaque look.
  Behind cards there is only the soft animated background,
  so card blur reads as frosted colour — the sharp-text
  blur shows on header, dock and sheets.
- Used % fix (user: unplugged at 100%, phone at 94%, Used
  read 8.4% (585 mAh) in 1h23m). Root cause: percent was
  counter mAh divided by the health-estimated capacity
  (~6975, not design 7500) and the raw counter drop itself
  exceeded the displayed level drop, with no check against
  the net level movement. Now when the counter total
  diverges from the net level movement by more than
  max(1 point, 15%), percent and mAh splits scale together
  so Used matches the level drop (8.4% (585 mAh) at
  100->94 becomes 6.0% (418 mAh)), screen on/off keep
  their share, and Active/Idle %/h use the same basis.
  Small drops keep fractional counter precision; charging
  periods mirror the same rule.

## v0.4.39 (2027-01-01) — Save animation everywhere
versionCode 51. No internet permission, no new permissions.
Every existing option, setting, info row and history kept.
363 unit tests pass (12 new V0439 save-animation/glass tests).
Testkey build in output/; own-key signing pending.
Not phone-tested yet.

- One shared component (`SaveAnim.kt`): MorphSaveButton +
  PillToast, used at every save/confirm place. Sheet option
  select moves an accent border + tick and changes the Save
  button text ("Save <option>"); the Save pill shrinks to a
  circle with progress, shows a green tick only after the
  real work succeeds, a red X on error, and red (never
  green) for destructive work (delete log, reset stats,
  cancel test, clear date). Then a pill toast
  ("<thing> saved \u2022 View") replaces every system Toast.
- Covered: all option sheets (Theme, Animation intensity,
  notification icon/refresh/appearance, Alerts thresholds,
  quiet hours, alert volume, die-by warning, session mode,
  phone brand, charger compare A/B, streak target), design
  capacity, custom colour Apply/Copy, wake-up clock, battery
  replaced date, rename charger, log filter Apply, reset
  stats, delete log, backup export/import, CSV/PDF export,
  share report/passport/log, copy diagnostics/passport/log/
  colour, calibration and voltage records, Hz test
  start/stop-save/cancel, Shizuku grant, setup Done, info
  sheets. Small toggles, accent swatches and segmented
  controls stay instant (border/pill toast only).
- Truthful results: SAF picker cancel returns the button to
  idle with no tick and no "saved" claim; export/import tick
  only after the real file write/restore; share tick means
  "ready to share", never "saved"; validation errors shake
  the button, keep the sheet open and show a red pill.
  Double-tap is ignored while busy; pending SAF/share state
  survives rotation and the result lands as a pill toast.
- Motion OFF or system animator scale 0 = instant, no stuck
  half-state. Accent/theme matched in Light/Dark/AMOLED,
  48dp+ targets, English UI.
- Premium animated background + liquid glass (Glass trial
  ON only, default OFF): four large soft accent blobs drift
  on slow 14-18s paths behind liquid-glass cards and dock
  (saturated translucent fill, edge shine, inset highlight)
  in Light/Dark/AMOLED, also on the charging screen.
  Motion OFF / animator scale 0 = static frame; animation
  stops when paused, detached or the window is hidden, so
  screen-off/background costs nothing. Text and muted
  contrast stay >= 4.5:1 over the worst blob for every
  accent, including extreme custom colours (unit-tested).
  Native radial-gradient rendering, no copied code.

## v0.4.38 (2026-12-31) — Notification never silently stale
versionCode 50. No internet permission, no new permissions.
Every existing option, setting, info row and history kept.
351 unit tests pass (11 new V0438 stale-notification tests).
Signed with the developer's own key; installs over
previous own-key builds. Not phone-tested yet.

- Screenshot: 2026-12-31 11:16 lockscreen, MiraVolt copy
  40 minutes old (Used 1.1% in 12m recorded, 92%), MiraHz
  6 minutes old. Audit of every path that can leave the
  copy over 15 minutes old, and what closed it:
- Exact alarm not allowed fell back to an inexact alarm
  Doze/ColorOS can defer for hours, with guidance hidden
  inside Diagnostics. Now: a Home banner on every open
  until Alarms and reminders is allowed (Remind me
  tomorrow snoozes it for a day), plus always-visible
  rows in Settings > Notifications and Permissions and
  the Diagnostics button. The option never disappears.
- The watchdog chain ran at exactly the 15-minute stale
  bound, so one deferral broke it by the whole deferral;
  the one-off job was 15m latency / 20m deadline, stale by
  design, and its re-arm could let the chain die. Now:
  watchdog and one-off job run every 10 minutes (deadline
  15m), the job chain force re-arms on every fire, and
  schedule failures are checked and logged.
- Wake/start refresh could be skipped by the "Don't
  update when screen is off" gate (SCREEN_ON race, dark
  restart at the same level leaving the basic copy).
  Wake, unlock and service (re)start now always post;
  the ticker still respects the gate, bounded at 15m,
  and the setting subtitle says so honestly.
- A system-killed service waited for the next lane;
  install-over killed service + wake receiver with no
  resurrection lane. Now onDestroy arms watchdog/job for
  60 seconds (never on Service OFF/boot-blocked), and
  MY_PACKAGE_REPLACED restarts lanes and posts after an
  update without opening the app. Screen on/unlock
  cannot be manifest receivers on Android 8+, so the
  lanes must keep the service alive before wake.
- Stale recovery: app open/resume and every background
  lane post directly when the copy is 15m+ old or never
  posted, instead of trusting a possibly blocked service
  restart. Notifications turned off / channel set to
  None in system settings no longer fake a fresh time.
- Proof in the log: every skip decision now logs its
  reason (screen-off gate, throttle, minimum interval,
  lane blocked), watchdog arm/fire lines carry lane type,
  exact-alarm state, standby bucket and lateness (a fire
  over 2m late logs "alarm was deferred"), job failures
  and stops log, wake posts over the 5s target warn.
  Background health adds App standby bucket and
  Notifications rows, so rare/restricted bucket or
  blocked notifications show as the named cause.


## v0.4.37 (2026-12-31) — Period never resets to 0s
versionCode 49. No internet permission, no new permissions.
Every existing option, setting, info row and history kept.
340 unit tests pass (15 new V0437 period tests).
Signed with the developer's own key; installs over
previous own-key builds. Not phone-tested yet.

- Root cause of the 2026-12-31 02:07 screenshot (fresh
  notification, Used 0.0% (0 mAh) in 0s since unplug, Screen
  on/off 0s, Deep sleep/Awake 0s, Active/Idle Measuring at
  82% after long unplugged use): any period-state mismatch
  rewrote the period start to "now" — a missed unplug while
  the service was dead, a charging-status flicker, plugged-
  not-charging, or the first wake after install-over. One
  flicker sample or a 2% gauge bounce in history did the
  same through the old derivation.
- Fix, period derives from history: the last real
  plug-to-unplug transition in the samples is the start;
  service restart, process kill and install-over keep the
  same period. A single flicker/blip sample with no level
  or counter gain is ignored, and a quick 2% level bounce
  with a flat/falling counter no longer resets Used. A
  period already reset in the middle of continuous use
  repairs itself from the samples.
- Fix, honest label: "since unplug" only when the unplug
  moment is actually known (recorded event or observed
  transition). Otherwise the window reads "recorded" —
  Used/screen/deep-sleep numbers come from that recorded
  window, gaps stay Not observed, and 0s appears only when
  nothing is recorded yet or the unplug just happened.
- Period identity is the plug state, not the charging
  status. Samples now store plug state and clock bases, so
  deep sleep derives across restart; unknown sleep reads
  Measuring, never a fake 0s.
- Proof in the log: Diagnostics Event log gains Period
  lines with the period start and its source (unplug event
  / derived from history / fallback). Current session card
  shows Period start with the same source. Drain card
  since-unplug rows use the same resolved period, so one
  flicker sample can no longer empty them to Measuring.

## v0.4.36 (2026-12-30) — Stable background engine, honest numbers
versionCode 48. No internet permission. One new OPTIONAL
permission: SCHEDULE_EXACT_ALARM (user grants it in system
settings; app works without it). Every existing option,
setting, info row and history kept. 325 unit tests pass
(19 new V0436 tests). TESTKEY signed build; sign with your
own key before installing over an own-key build.
Not phone-tested yet.

- Root cause of the 2026-12-30 stale notification (8:37 PM
  copy still on the lockscreen at 10:57 PM, fresh only after
  opening the app): both wake lanes were inexact — the
  setAndAllowWhileIdle watchdog and the periodic job can
  both be deferred for hours by Doze/ColorOS standby, the
  stored watchdog time blocked re-arming a dropped alarm,
  and a background foreground-service restart can be blocked
  with the failure swallowed silently. Battery exemption
  alone does not fix any of those.
- Fix, exact-alarm lane: with "Alarms & reminders" allowed
  (Diagnostics > Background health > Allow exact alarm) the
  15-minute watchdog is exact and may restart the service.
  Without it the inexact lanes still run. The watchdog also
  re-asserts its existing trigger with the system instead
  of trusting a stored time, and a one-off latency job chain
  runs beside the periodic job.
- Fix, plug/unplug: the manifest receiver now posts the
  notification directly before restarting the service, so
  unplugging refreshes it without opening the app even if
  the service start is blocked.
- Fix, screen on/unlock: refresh runs before sampling and
  the log records the measured wake-to-update time
  (target under 5 seconds).
- Fix, notification never vanishes while Service is ON:
  dismissing it re-posts it, the service heartbeat re-posts
  a missing copy, Recents swipe arms a 1-minute restart.
  Only Service OFF stops it. Force stop is an Android hard
  limit: nothing can run after it until the app is opened.
- Fix, invented screen-off drain: sample gaps over 30
  minutes are now "Not observed" with their drain labelled
  est. and no %/h. Screen on/off rates come only from
  observed segments; deep sleep stays clock-measured,
  awake screen-off reads unknown across a gap. The
  screenshot shape (2h20m gap) no longer reads Screen off
  10.3%/h.
- New, Diagnostics Event log (MiraHz shape): newest first,
  grouped repeats, search, manual Info/Warning/Error filter
  popup, Refresh/Copy/Share/Delete, 2MB cap auto-trim to
  the newest 1MB. Service, watchdog, job, notification,
  plug/unplug, screen, sample gaps and crashes are logged.
  Background health adds Last sample, Exact alarm, Next
  watchdog and Recent sample gaps.
- Fix, App Usage double count: screen time now comes from
  usage-event foreground intervals, merged per app and
  unioned for the total, so overlaps count once and the
  total matches system screen-on instead of reading
  14h15m beside 3h26m. Per-app mAh uses the corrected
  times. Background (vampire) foreground uses the same
  intervals.
- Fix, accent mismatch: Light/Dark/AMOLED surfaces (bg,
  cards, tiles, sheets, dock, inputs) now derive from the
  chosen accent; no fixed violet/lavender tint remains when
  the accent changes. Widget and notification colour
  follow the accent too. Launcher icon keeps its identity.
- Stability: crash handler leaves evidence in the log,
  notification age seeds from the last real post, usage
  event scan is capped, log writes never block callers.

## v0.4.35 (2026-12-29) — Background updates that actually wake up
versionCode 47. No internet permission, no new permissions.
Every existing option, setting, info row and history kept.
306 unit tests pass (25 new V0435 background/screen-on tests).
Signed with the developer's own key; installs over
previous own-key builds. Not phone-tested.

- Fix, stale notification (2026-12-29 screenshot: lockscreen
  copy from 10:45 AM still shown at 1:45 PM): the watchdog
  was an inexact repeating 15-minute alarm, which Doze and
  ColorOS standby can defer for hours, and every service
  start/app open reset its first trigger another 15 minutes
  out. Now a one-shot setAndAllowWhileIdle chain: each fire
  re-arms the next, and scheduling is idempotent — a pending
  trigger is never pushed later. No exact-alarm permission.
- New, second background lane: a persisted periodic
  JobScheduler job (15 min, 5 min flex) that samples,
  re-posts the notification and restarts the service, so if
  one lane is held back by the system the other still wakes
  the app. Both lanes are cancelled when Service is OFF.
- Fix, Recents swipe: removing MiraVolt from Recents now
  arms the watchdog for 1 minute and tries to restart the
  service immediately, instead of leaving a stale
  notification behind if ColorOS kills the service.
- Fix, Screen-on mismatch (Screen on 34m beside Screen-on
  since unplug 4m): both Home cards now read one shared
  current-period calculation. While charging the Drain row
  reads "Screen-on this charge"; the row is always kept.
- New, Diagnostics "Background health" card: Service on/off,
  last notification update, last watchdog, last background
  job and service heartbeat (time + age), and whether
  battery optimization is exempt. If not exempt, an "Open
  battery settings" button opens the system list — MiraVolt
  requests no permission and changes nothing itself. The
  same lines are included in copied diagnostics.
- Fix, start-after-boot respected by both lanes: the
  persisted job survives reboot, so with Service ON and
  "Start measuring after boot" OFF it could sample, post
  the notification and restart the service after a restart.
  Boot now always clears the stale watchdog trigger and
  sets a transient boot-blocked flag; both lanes (and
  battery low/okay) skip sampling/posting/restarting while
  it is set. Opening the app, plugging/unplugging, or
  toggling Service clears it and measuring resumes. The
  flag is never included in backups. The service itself is
  covered too: if the persisted job fires before the boot
  receiver and starts it, the boot receiver stops it again
  (the job is kept for when the flag clears), and the
  service start, ticker, dynamic receiver, notification
  refresh and every sample/alert path re-check the flag, so
  nothing samples or posts while boot-blocked.
- Honest period start: if a plug/unplug flip happened while
  the service was dead, the period still starts when
  MiraVolt discovers it — it is not backdated to a guessed
  time, so the period can read shorter than the system's
  "last charged" time. Background health now shows why.

## v0.4.34 (2026-12-28) — Electric current on top, App usage left
versionCode 46. No internet permission, no new permissions.
Every existing option, setting, info row and history kept.
281 unit tests pass (4 new V0434 placement tests).
Signed with the developer's own key; installs over
previous own-key builds. Not phone-tested.

- Change, Home card placement (user order from the 0.4.33
  screenshot, big empty space under Overnight prediction):
  Electric current graph card moved to the top, full width
  directly under the hero. App usage moved from the right
  column into the left column under Overnight prediction.
- Final Home order: hero (level + time left), Electric
  current, then masonry left Current session / Battery
  health (compact) / Overnight prediction / App usage
  beside right Drain / Die-by / Last 24 hours / Live
  (compact), then Battery temperature graph and Live
  details full width. Four cards per column, balanced.
- Nothing else changed: header full "MiraVolt" + scroll
  collapse animation, %/h-first lines, titles wrap never
  cut, all tap destinations same.

## v0.4.33 (2026-12-28) — Home cards reorganized, no empty space
versionCode 45. No internet permission, no new permissions.
Every existing option, setting, info row and history kept.
277 unit tests pass (7 new V0433 layout/order/title/no-loss).
Signed with the developer's own key; installs over
previous own-key builds. Not phone-tested.

- Change, Home importance order (user-approved preview):
  hero full width (level %, state/temp/plugged chips, Time
  left screen on/off inside hero — Remaining card merged
  in, tap still opens History; charging shows Time to
  full), then two-column masonry: Current session /
  Battery health (compact) / Overnight prediction beside
  Drain / Die-by / Last 24 hours / Live (compact mA, W,
  temp) / App usage, then Electric current graph, Battery
  temperature graph and Live details full width.
- Fix, empty space: paired rows stretched to the taller
  card (gap under Drain beside long Battery health).
  Masonry columns are independent, cards keep content
  height, 12dp gaps only.
- Fix, cut titles ("Current sess...", "Battery tem..."):
  card titles were single-line ellipsized; they now take
  remaining width and wrap to 2 lines, full name always.
- Battery health compact on Home: %, quality label, mAh
  of design, cycles + source; tap opens History full
  health detail (big cycles card moved there with it).
  Live compact tap scrolls to Live details (voltage,
  technology, counter level, health system, plugged,
  charge remaining, heat advice all kept below).
- Half-card rows stacked (label above, value below) so
  rate-first session lines and drain estimates wrap in
  full instead of squeezing. Header full "MiraVolt",
  scroll collapse/expand and notification %/h-first
  unchanged from 0.4.32. Glass trial still default off.

## v0.4.32 (2026-12-28) — header title full + scroll collapse, %/h first
versionCode 44. No internet permission, no new permissions.
Every existing option, setting and history kept. 270 unit
tests pass (6 new V0432; V048/V032 order asserts updated).
TESTKEY signed build; sign with your own key before
installing over an own-key build. Not phone-tested.

- Fix, header title clipped to subtitle width (2026-12-28
  18:06 screenshots: "MiraV" over SETTINGS, "MiraVol" over
  APPEARANCE, "Mira" over ALERTS): titles column was
  wrap_content and measured to the subtitle. It now takes
  all remaining header width (weight 1), title single-line
  full width — full "MiraVolt", one string, every screen,
  independent of subtitle length. Header look otherwise
  unchanged (no 0.4.30 opaque/scrim).
- New, header collapse on scroll: scrolling down slides,
  fades and slightly scales the header away; scrolling up
  or back near the top brings it back. Animated transition
  (Decelerate, Motion/intensity respected, animator scale
  0 = instant); reversing scroll mid-animation re-aims
  from the current position with duration scaled to the
  remaining travel, so it turns around smoothly.
- Change, rate first (user-approved preview): Screen
  on/off lines now "6.7%/h • 2h 47m • 18.8% (1336 mAh)"
  in notification and in-app Current session card (shared
  screenSplitValue). Charging line rate first too:
  "Charged: 24.5%/h • +4.5% (339 mAh) in 11m since
  plug-in"; session dialog speed first. No honest rate =
  line starts with time/percent, no empty slot or double
  separator.

## v0.4.31 (2026-12-28) — header revert to v0.4.29
versionCode 43. No internet permission, no new permissions.
Every existing option, setting and history kept. TESTKEY
signed build; sign with your own key before installing over
an own-key build. Not phone-tested.

- Revert: the v0.4.30 header overlap fix (opaque top scrim,
  always-opaque dockSurface header, measured content
  padding) clipped the header title to "MiraV" on the
  phone (2026-12-28 16:58 screenshot). User asked for the
  previous header back. MainActivity.kt is byte-identical
  to v0.4.29 again; full "MiraVolt" title + subtitle on
  every tab.
- Kept from v0.4.30, untouched: stale-notification gate
  (15m age / level / plug flip), screen-on lockscreen
  catch-up, 15-minute watchdog, post time always shown,
  drain/screen split same fraction, "since unplug" label.
- Regression: V0431Test asserts no scrim over the header,
  v0.4.29 header surface/padding, full title and every
  tab subtitle in source.

## v0.4.30 (2026-12-28) — screenshot mismatch fix: stale notification, Active drain, header overlap
versionCode 42. No internet permission, no new permissions.
Every existing option, setting and history kept. 261 unit
tests pass (5 new V0430 screenshot-case probes). TESTKEY
signed build; sign with your own key before installing over
an own-key build. Not phone-tested.

- Root cause: period start was right (Used 1h at 2:50 PM =
  since unplug ~1:50 PM, matching system "last charged
  2h20m ago" at 4:10 PM); the notification itself was 80m
  stale. "Don't update when screen is off" (default ON)
  skipped every dark refresh with no age cap, and if
  ColorOS killed the service the dynamic screen-on receiver
  died with it, so lockscreen wake never caught up.
- Fix: screen-off gate now always refreshes on plug flip,
  level change, or 15m age; screen-on/user-present refresh
  is forced (lockscreen wake, before unlock); a 15-minute
  inexact watchdog alarm (no new permission) samples,
  re-posts the notification and restarts the service even
  if it was killed; notification always shows its post
  time; a rich-build failure posts the basic copy instead
  of failing silently stale; the service samples every 5m
  so history gaps stay short.
- Fix: Active drain sat on "Measuring" beside Screen on
  30m/2.9% because drainStats discarded >30m segments
  while periodStats split them. Segments up to 2h now
  split by the same screen-on fraction in both helpers,
  with a labelled period-split est. fallback. Idle 8.1%/h
  above screen-on was partly this asymmetry; awake
  screen-off time (71.7% in the screenshot) can still make
  idle genuinely high.
- Used/Charged line now names its window: "since unplug" /
  "since plug-in" (system Battery totals are today's).
- Fix: floating header is always opaque (even Glass trial)
  with an opaque top scrim and content padding from the
  measured header height, so scrolled Settings rows no
  longer peek around/through the header as overlap.

## v0.4.29 (2026-12-28) — Chowkidar round-13 FAIL fix: midpoint ambiguity band
versionCode 41. No internet permission, no new permissions. Every
existing option, setting and history kept. 256 unit tests pass
(6 new V0429 probes; the 5 hole probes failed on 0.4.28 logic
first with the exact hole numbers below, the preserve probe
passed before and after; 0.4.28 was never delivered —
Chowkidar FAILed it, this replaces it). TESTKEY signed build;
sign with your own key before installing over an own-key build.
Not phone-tested.

- Fix, midpoint flip: nearest-cluster assignment (v0.4.28)
  flipped at the exact geometric midpoint of the competing
  centres, so a prior/later/peak sample derived just on the
  other side of the midpoint — 10200 against 15000/7500
  (midpoint 10607), 6300/5950 against 7500/5000 (midpoint
  6124) — was assigned to the wrong side only and its
  peak/trough never capped the recovery/undone run: tie
  prior/later and clean-tie prior/later won (glitch 3000),
  the low mirror won (1000), a band prior blocked a genuine
  low 1% through segment-slopes-to, an override majority
  peak in the band let the recovery meet the 2% requirement
  (glitch 1000), discharge read 4.0% (600 mAh), a band
  recovery sample destroyed a genuine split dip+recover,
  and a band full undo (split or in one block) read as a
  partial dip and won. A sample within the tight 5%
  tolerance of the midpoint — the app's corroboration
  resolution, so it is nearer one centre by less than that
  resolution — and tight to neither centre is now honestly
  ambiguous and assigned to both sides, capping both; close
  clusters (8400/7500, band sample 7900) the same. Outside
  the band the nearer centre still owns the sample: genuine
  runs past a clearly other-side peak (9500 and just-outside
  10000 against 15000/7500, 7000 against 5000/7500), a
  just-outside 11250 cap, and the v0.4.28 genuine
  14038/12500/8790 near-cluster outcomes are preserved.

## v0.4.28 (2026-12-28) — Chowkidar round-12 FAIL fix: nearest-cluster assignment, dip+recover credit
versionCode 40. No internet permission, no new permissions. Every
existing option, setting and history kept. 250 unit tests pass
(6 new V0428 probes; the 5 hole probes failed on 0.4.27 logic
first with the exact hole numbers below, the preserve probe
passed before and after; 0.4.27 was never delivered —
Chowkidar FAILed it, this replaces it). TESTKEY signed build;
sign with your own key before installing over an own-key build.
Not phone-tested.

- Fix 1, near-cluster prior/later outside the exact tight
  group: a prior sample derived 14038 (7300 at 52%, 6.4% below
  the 15000 cluster; 7420 just outside tight membership) or a
  later undo derived 14038 was invisible to the retained cap,
  so a recovery/undone run won the tie (glitch 3000), the low
  mirror won with 1000, a stuck segment blocked a genuine low
  1% through segment-slopes-to, and discharge read 4.0%
  (600 mAh). Relevant samples and segment endpoints are now
  assigned to the nearest competing cluster centre in log
  space (geometric midpoint), not exact tight membership.
- Fix 2, 15% boundary: a clean-tie prior/later derived 12500
  against a 15000 target and an override majority peak derived
  8790 against a 7500 majority sat just outside the 15%
  relevant cluster, so the recovery won (glitch 3000 / 1000).
  Nearest assignment has no 15% flip: both are nearer their
  own cluster than the competing one and cap the recovery;
  the ties are honestly null and the majority stands.
- Fix 3, split dip+recover: a genuine run split by an
  interleave, then a partial dip and recovery to its end, was
  destroyed by the later trough while the same dip+recover in
  one block stood. Retained territory is credited when the dip
  never reaches the run start and the level recovers to the
  run end (high, low and override mirrors stand). A dip to the
  run start is a full undo and earns no credit even if it
  recovers again, split or in one block — the in-block
  50% -> 52% -> 50% -> 52% oscillation that won on 0.4.27 is
  now honestly null, same as the split form. Partial dip
  without recovery stays destroyed; genuine near-cluster
  slope and the counter-reset net 1% segment keep standing.

## v0.4.27 (2026-12-28) — Chowkidar round-11 FAIL fix: block-splitter retained territory
versionCode 39. No internet permission, no new permissions. Every
existing option, setting and history kept. 244 unit tests pass
(7 new V0427 probes; the 6 hole probes failed on 0.4.26 logic
first with the exact hole numbers below, the preserve probe
passed before and after; 0.4.26 was never delivered —
Chowkidar FAILed it, this replaces it). TESTKEY signed build;
sign with your own key before installing over an own-key build.
Not phone-tested.

- Fix, block-splitter bypass: a slope run was judged only
  inside its own contiguous block of relevant samples, so one
  interleaved sample from the other cluster split the block
  and hid relevant samples in other blocks — prior drift /
  trough before the run, or undo after it. A trough recovery
  50% -> 51% -> 52% after a prior 52% won a tie (glitch 3000
  accepted), the low mirror won with 1000, a majority recovery
  58% -> 59% -> 60% after drifting 60% -> 61% -> 58% met the
  override's 2% slope requirement (glitch 1000 accepted), a
  split stuck drift blocked a genuine low 1% through the
  segment-slopes-to check, a run undone in another block still
  won its tie, and the discharge mirror read 4.0% (600 mAh).
  A run now counts only for retained new territory over all
  relevant samples: its end past the prior relevant maximum
  (and its own start), minus the later undo below its end
  among later relevant samples, must reach its span — not the
  global net, so a distant same-cluster sample after a drift
  still cannot inflate the cap. The ties are honestly null
  both, the majority and the genuine low reference stand, and
  discharge mAh is honestly null. Genuine monotonic movement
  retained in flat repeats in another block, a genuine
  majority slope past an earlier lower majority sample and
  the counter-reset net 1% segment keep their span.

## v0.4.26 (2026-12-28) — Chowkidar round-10 FAIL fix: block net, contiguous run, drift net +1
versionCode 38. No internet permission, no new permissions. Every
existing option, setting and history kept. 237 unit tests pass
(4 new V0426 probes; the 3 hole probes failed on 0.4.25 logic
first with the exact hole numbers below, the preserve probe
passed before and after; 0.4.25 was never delivered —
Chowkidar FAILed it, this replaces it). TESTKEY signed build;
sign with your own key before installing over an own-key build.
Not phone-tested.

- Fix 1, distant/interleaved same-cluster net cap: the net cap
  on slope span ran over every relevant sample, so a drifting
  glitch cluster (7500 at 50% -> 7650 at 51% -> 7200 at 48% ->
  7350 at 49% -> 7500 at 50%) plus a distant 7800 at 52% after
  sane flat repeats won a tie (sane 1500 null, glitch 3000
  accepted), interleaved drift the same, and an earlier
  majority 4350 at 58% before a stuck witness let a drifting
  majority meet the override's 2% slope requirement (sane
  1500 null, glitch 1000 accepted). Span is now one run inside
  one contiguous block of relevant samples, net of that block
  only: the tie is honestly null both, the majority stands.
- Fix 2, run across gaps/interleaves: segments over
  noncontiguous intervals {50, 53} joined into one run of
  span 2 across sane interleaves or a level jump and flipped
  tie (glitch 3000 accepted) and override (glitch 1000
  accepted). Adjacent segments now join only with contiguous
  intervals and no forward jump past the previous segment's
  end; separated segments are separate runs.
- Fix 3, drift net +1 decisive: a low glitch cluster drifting
  2500 at 50% -> 2550 at 51% -> 2450 at 49% -> 2500 at 50% ->
  2550 at 51% capped its recovery span 2 to a decisive
  genuine-looking 1% and won the tie (glitch 1000 accepted),
  and a high cluster's stuck drift net +1 blocked a genuine
  low 1% through the segment-slopes-to check. A run whose net
  movement is below its span (or whose block leaves its net
  range) now counts for nothing, not as a genuine 1%.
  Genuine monotonic 1%/2%, flat pause, partial overlap ending
  net +2 and the counter-reset net 1% segment keep their span
  and still stand.

## v0.4.25 (2026-12-28) — Chowkidar round-9 FAIL fix: drift oscillation span
versionCode 37. No internet permission, no new permissions. Every
existing option, setting and history kept. 233 unit tests pass
(3 new V0425 probes, each failed on 0.4.24 logic first with the
exact hole numbers below; 0.4.24 was never delivered —
Chowkidar FAILed it, this replaces it). TESTKEY signed build; sign
with your own key before installing over an own-key build. Not
phone-tested.

- Fix, drift manufactures slope span: distinct level intervals
  (v0.4.24) still counted drift as a 2% span — a glitch cluster
  derived 15000 x4 by drifting 7500 at 50% -> 7650 at 51% ->
  7350 at 49% -> 7500 at 50% covers distinct intervals 50 and
  49 and beat sane 4500 at 60% x4 flat in a tie (sane 1500
  null, glitch 3000 accepted); a stuck witness 3000 at 60%
  against a sane majority drifting 4500 at 60% -> 4550 at 61%
  -> 4450 at 59% -> 4500 at 60% met the override's 2%
  majority-slope requirement the same way (sane 1500 null,
  glitch 1000 accepted). Counter-varying counters, 3-interval
  drift (50% -> 51% -> 48% -> 49% -> 50%, whose recovery run
  is contiguous monotonic), drift ending net +1, a drifting
  high cluster whose stuck segments slope to the low value,
  and discharge mirrors were the same. Slope span is now only
  the distinct intervals of one contiguous monotonic run,
  capped by the net directional movement of the relevant
  samples — in the tie span and segment-slopes-to check, the
  clean-tie self-consistent spans and median-agreement check,
  and the override agreeing span. A monotonic up-2 run then
  fully undone (level returns to the run start) nets to zero
  and counts for nothing, decided as the same family: the tie
  is honestly null both and the majority stands (sane 1500
  counts, glitch 1000 null). Genuine monotonic movement, the
  counter-reset net 1% segment and partial overlap ending net
  positive keep their span and still stand.

## v0.4.24 (2026-12-28) — Chowkidar round-8 FAIL fix: oscillation span and median pair
versionCode 36. No internet permission, no new permissions. Every
existing option, setting and history kept. 230 unit tests pass
(3 new V0424 probes, each failed on 0.4.23 logic first with the
exact hole numbers below; 0.4.23 was never delivered —
Chowkidar FAILed it, this replaces it). TESTKEY signed build; sign
with your own key before installing over an own-key build. Not
phone-tested.

- Fix 1, oscillation manufactures slope span: a glitch cluster
  derived 15000 x4 by oscillating 7500 at 50% -> 7650 at 51%
  twice against sane 4500 at 60% x4 flat summed the same
  50-51% interval twice into a 2% slope span and won the tie
  (sane 1500 null, glitch 3000 accepted); a stuck witness
  3000 at 60% against a sane majority oscillating 4500 at
  60% -> 4550 at 61% twice met the override's 2%
  majority-slope requirement the same way (sane 1500 null,
  glitch 1000 accepted). Slope span is now distinct level
  intervals covered, never summed repeats — in the tie span,
  the clean-tie self-consistent spans, the override agreeing
  span and aggregate (per-interval median delta), the
  candidate-slope target (per-interval median slope) and the
  level-fit excess. The tie is honestly null both, the
  majority stands (sane 1500 counts, glitch 1000 null), and
  a genuine distinct 2% span still counts as slope evidence.
- Fix 2, wide spread tight pair far from median: derived
  votes 7500, 7500, 9600, 9800, 11000, 12000, 15000, 15000
  supported the fake upper median 11000 with the 9600/9800
  tight pair ~13% below it, inside the old 15% window (sane
  1500 null, glitch 2200 accepted). The supporting pair must
  now sit tight to the median itself, within 5%; spread
  votes around a tight pair at the median still stand.

## v0.4.23 (2026-12-28) — Chowkidar round-7 FAIL fix: tie, witness and spread guards
versionCode 35. No internet permission, no new permissions. Every
existing option, setting and history kept. 227 unit tests pass
(4 new V0423 probes, each failed on 0.4.22 logic first with the
exact hole numbers below; 0.4.22 was never delivered —
Chowkidar FAILed it, this replaces it). TESTKEY signed build; sign
with your own key before installing over an own-key build. Not
phone-tested.

- Fix 1, both sides slope tie: derived votes tied 3 vs 3 and
  both clusters sloped self-consistently (glitch 15000 over 2%,
  sane 7500 over 1%) and the span contest picked the glitch —
  sane gain 1500 null, glitch 3000 accepted; 4 vs 4, a 3%-vs-1%
  span contest, the sane-wider mirror and discharge were the
  same. Slope evidence on both sides is now evidence for
  neither, whatever the span difference: honestly null both,
  while sane slope against glitch flat repeats still picks sane.
- Fix 2, equal clusters within 15%: glitch derived 8400 x3 flat
  against sane 7500 sloping merged into one loose cluster and
  the upper median 8400 stood (sane 1500 null, glitch 1680
  accepted); exact-15% 8625, flat equal clusters, two samples
  12-15% apart and discharge were the same. Equal tight
  clusters (votes split at gaps over 5%) holding most votes are
  now a tie at any separation, resolved by slope evidence or
  honestly null — no 15% threshold discontinuity.
- Fix 3, same-level/gap-2 witness duplicate: counter-reset and
  jump-up shapes whose witness sat at the same level as the
  offset cluster (5925 at 79% -> 4000 at 79% -> 3925 at 78%
  duplicated read 1.48% instead of 1.0% (75 mAh); jump-up
  0.67%) or 2% away in level (6075 at 81% read 3.48% for a 3%
  drop; jump-up 2.67%) got no duplicate discount and, at gap 2,
  no corroboration. A counter-discontinuity witness next to the
  offset cluster now corroborates at any level gap and earns
  the discount, guarded by the offset size (reset/jump-up
  implied level within 28 points of stated; the v0.4.20 stuck
  candidate sits 30 points off and still cannot flip a
  majority).
- Fix 4, wide spread fake median: derived votes 7500, 7500,
  9000, 10000, 11000, 12000, 15000, 15000 with no tight
  majority made the isolated upper median 11000 a fake
  consensus (sane 1500 null, glitch 2200 accepted). A median
  with no tight pair of votes near it is now honestly null;
  spread votes around a tight pair at the median (v0.4.21)
  still stand.

## v0.4.22 (2026-12-28) — Chowkidar round-6 FAIL fix: reference vote redesign
versionCode 34. No internet permission, no new permissions. Every
existing option, setting and history kept. 223 unit tests pass
(5 new V0422 probes, each failed on 0.4.21 logic first with the
exact hole numbers below; 0.4.21 was never delivered —
Chowkidar FAILed it, this replaces it). TESTKEY signed build; sign
with your own key before installing over an own-key build. Not
phone-tested.

- Fix 1, tie slope candidate on the sane side: derived votes
  tied 3 vs 3 (glitch 15000 flat repeats vs sane 7500 sloping
  over 2%) and the below-median direction guard returned the
  upper median 15000 — sane gain 1500 null, glitch 3000
  accepted; discharge Used read "1.0% (150 mAh)" for a 2%
  drop; 2 vs 2, 4 vs 4, 5 vs 5 and sane-first order were the
  same, and a below tie 2 vs 2 (stale 2500 pair against a
  20-21% majority) flipped to 2500. A clean tie is now
  resolved by slope evidence: self-consistent slope segments
  moving at least 2% and outmoving the opposing side pick
  that side; with only weak slope evidence a below-median
  candidate cannot flip the median. Sane 1500 counts, glitch
  reads null, discharge reads 2.0% (150 mAh).
- Fix 2, tie/two-sample 20-25% disagreement: a 3 vs 3 tie
  only 20% apart (glitch 9000 flat vs sane ~7500, jump
  segment sloping to 9000), its flat and 9375 variants, and
  two samples derived 9000 vs 7500 all let the upper median
  stand because disagreement meant 25% — glitch 1800
  accepted, sane 1500 null. Disagreement is 15% everywhere;
  a tie with no slope-evidence majority and two disagreeing
  samples are honestly null, neither gain can be guarded.
- Fix 3, flat duplicates x3: counter-reset/jump-up shapes
  with the last sample repeated x3 read 2.490%/1.670%
  instead of 2.0% (mAh null) because the duplicate discount
  covered only one repeat. With a level-adjacent progression
  witness (80 -> 79, 50 -> 51) flat duplicates of the offset
  majority now count once toward the 2%-slope threshold —
  distinct evidence, not persistence; a same-level witness
  gets no discount, so the v0.4.20 single-witness majority
  still holds. Both shapes read 2.0% again at any duplicate
  count.
- Fix 4, duplicate-discount abuse: a sane majority of 3
  containing one flat duplicate was discounted to 2, so a
  single 6000/9000 witness flipped it through one stuck/jump
  segment (sane 1500 null, glitch 1200/1800 accepted). An
  override candidate only 15-25% from the median is now
  ambiguous small-offset/stuck evidence and the majority
  wins; a real counter reset/jump-up offset is far (>25%).
- Fix 5, close-15% early return picked the minority: a
  single witness derived 6520 within 15% of a ~7483 majority
  was handed back as the reference instead of the median
  (sane 1500 null, glitch 1304 accepted; witness 6600/8500
  variants at +20% and +40% the same). Agreement now
  returns the median vote, and a direct gain against a
  derived reference must match the level gain within +-2%
  (level coarseness +-1%, reference error the rest), so
  glitch 1304/1320/1700 and the +40% glitch gains read null
  while sane 1500/3000 count. Design-known degraded gains
  keep the loose bound.

## v0.4.21 (2026-12-28) — Chowkidar round-5 FAIL fix: guard holes
versionCode 33. No internet permission, no new permissions. Every
existing option, setting and history kept. 218 unit tests pass
(4 new V0421 probes, each failed on 0.4.20 logic first with the
exact hole numbers below; 0.4.20 was never delivered —
Chowkidar FAILed it, this replaces it). TESTKEY signed build; sign
with your own key before installing over an own-key build. Not
phone-tested.

- Fix 1, close-25% bypass: a single witness derived 6000/9000
  within 25% of a strict sane majority of 5-6 (~7500) flipped
  the reference through the loose early return (glitch gain
  1200/1800 mAh for +20% accepted, sane 1500 null). Candidate
  agreement with the median is now the 15% cluster tolerance;
  anything looser goes through the full override guards, so
  sane 1500 counts and 1200/1800 read null.
- Fix 2, above tie: derived votes tied 3 vs 3 / 4 vs 4
  (glitch 15000 vs sane ~7500) and the upper median
  arbitrarily picked the glitch cluster (glitch 3000 accepted,
  sane 1500 null). A tied vote with no strict majority is now
  honestly null, like two disagreeing samples — neither gain
  can be guarded, so both read null instead of a coin-flip
  reference.
- Fix 3, spread sane votes: sane derived votes spread around
  a tight median cluster of only 2 let one 1% stuck/jump
  segment override them (glitch 3000/500 accepted, sane 1500
  null; discharge Used read "7.0% (1050 mAh)"). The 2%-slope
  requirement now counts every vote disagreeing with the
  candidate, not just the tight cluster, and spread
  non-candidate votes matching the tight cluster block the
  override. Sane 1500 counts, glitch reads null, discharge
  reads ~4.97% with mAh honestly null.
- Fix 4, flat duplicate: one exact flat repeat of the last
  sample inflated the counter-reset/jump-up offset majority
  from 2 to 3, the 2% rule blocked the override and Used
  read 2.481%/1.670% instead of 2.0%. That single repeat in
  the reset/jump-up shape (witness level-adjacent, continuous
  level progression) no longer counts toward the threshold;
  both shapes read 2.0% with mAh null again.

## v0.4.20 (2026-12-28) — Chowkidar FAIL fix: majority-count guard
versionCode 32. No internet permission, no new permissions. Every
existing option, setting and history kept. 214 unit tests pass
(4 new V0420 probes, 3 hole probes failed on 0.4.19 logic first,
reset/jump-up guard passed both; 0.4.19 was never delivered —
Chowkidar FAILed it, this replaces it). TESTKEY signed build; sign
with your own key before installing over an own-key build. Not
phone-tested.

- Fix: the count variant of the 0.4.19 hole — the 2%-slope
  requirement was keyed on candidate backing (3+ samples), so a
  glitch pair or a single witness plus a strict sane majority
  (5-6 derived votes) whose only level move was one 1% stuck/jump
  segment still defeated the majority reference. Above pair
  (7500 at 50% x2, derived 15000; majority 4500 at 60% -> 4650 at
  61%, median 7622, jump slope 15000): glitch 3000 mAh gain was
  accepted, now null. Below pair (majority 1500 at 20% -> 1525 at
  21%, median 7261, stuck slope 2500; stale pair 1250 at 50% x2):
  sane 1500 read null and glitch 500 was accepted, now reversed.
  Single witness (3000 at 60%, derived 5000; majority 4500 at
  60% -> 4550 at 61%): sane 1500 read null and glitch 1000 was
  accepted, now reversed. Discharge mirrors fixed too. The
  requirement is now keyed on the majority itself: a majority of
  3+ derived votes must slope to the candidate over at least 2%
  of level movement, however few samples corroborate the
  candidate; only a majority of 2 (counter reset 6000 at 80% ->
  4000 at 79% -> 3925 at 78%, and counter jump-up 3750 at 50% ->
  5750 at 51% -> 5825 at 52%) may still override on a single 1%
  slope segment, both still reading 2.0% with mAh null.
- Fix: with a derived (design-unknown) reference, a direct
  charging gain implying far less % than the level gained is now
  rejected (mirror of the +3% upper glitch bound) — the loose
  stuck bound alone accepted glitch 1000 mAh for +20% (implied
  13.4%) against a sane ~7459 derived reference. Design known
  keeps the loose bound, so a degraded battery gaining 1200 mAh
  for +20% against a 7500 design still counts.

## v0.4.19 (2026-12-28) — Chowkidar FAIL fix: majority reference
versionCode 31. No internet permission, no new permissions. Every
existing option, setting and history kept. 210 unit tests pass
(5 new V0419 probes, 4 failed on 0.4.18 logic first, reset/jump-up
guards passed both; 0.4.18 was never delivered — Chowkidar FAILed
it, this replaces it). TESTKEY signed build; sign with your own key
before installing over an own-key build. Not phone-tested.

- Fix: a glitch trio (derived 2500 x3, duplicate sample included)
  plus one stuck segment in a strict sane majority (derived ~7500
  x5, 4500 at 60% -> 4525 at 61% sloping to 2500) defeated the
  majority reference — sane charging gain 1500 mAh read null,
  glitch 500 mAh was accepted, discharge Used read "2.0% (50 mAh)"
  for a 1% net drop, and a 3-vs-3 tie flipped the same way. A
  below-median candidate backed by 3+ candidate-valued samples no
  longer overrides the derived majority, majority remaining
  counters must physically fit inside the candidate capacity, the
  corroborating witness must not be part of the same contiguous
  candidate cluster as a candidate segment (duplicate trio member
  is not independent), and the majority cluster's aggregate slope
  over all its level moves must match the candidate (one stuck or
  jump segment is not enough; with 3+ candidate samples the
  majority must slope to it over at least 2% of level movement).
  Counter-reset case (6000 at 80% -> 4000 at 79% -> 3925 at 78%)
  still reads 2.0% with mAh null, and the lone-witness counter
  jump-up shape still overrides its offset median.

## v0.4.18 (2026-12-28) — Chowkidar round-4 FAIL fix: candidate guard
versionCode 30. No internet permission, no new permissions. Every
existing option, setting and history kept. 205 unit tests pass
(2 new V0418 probes, each failed on 0.4.17 logic first; 0.4.17
was never delivered — Chowkidar FAILed it, this replaces it).
TESTKEY signed build; sign with your own key before installing
over an own-key build. Not phone-tested.

- Fix: a consistent glitch pair giving the lone segment
  candidate defeated the sane majority reference — level
  dropped 1% but Used read "7.0% (175 mAh)", and in charging
  a sane 1500 mAh gain was rejected. A candidate far from
  the derived median may override it only when a derived
  reference outside the candidate segment corroborates it,
  a strict majority's own segment slope is that candidate
  (the counter-reset case), and it fits every segment's
  level movement at least as well as the median.
- Fix: with only two disagreeing counter samples the
  upper median arbitrarily picked the wrong reference and
  a glitch direct gain of 4000 mAh was accepted. Two
  derived references disagreeing by over 25% now give an
  honest null reference, and a direct gain that cannot be
  guarded reads null instead of falling through to the
  no-counter plausible-battery branch.

## v0.4.17 (2026-12-28) — Chowkidar round-2 FAIL fix: robust reference
versionCode 29. No internet permission, no new permissions. Every
existing option, setting and history kept. 203 unit tests pass
(2 new V0417 probes, each failed on 0.4.16 logic first; 0.4.15
and 0.4.16 were never delivered — Chowkidar FAILed both, this
replaces them). TESTKEY signed build; sign with your own key
before installing over an own-key build. Not phone-tested.

- Fix: charging-detail direct-gain guard reference could be
  poisoned by a stale discharging sample when design capacity
  was unknown — a sane 1500 mAh gain was rejected and a glitch
  4000 mAh gain accepted. Only charging samples vote now.
- Fix: period reference trusted the earliest own-state sample
  even when it was itself the glitch (2000 mAh at 80% before
  sane samples read "3.0% (75 mAh)"). The reference is now a
  robust vote across own-state samples: median derived
  capacity, with sane segment deltas breaking the tie after a
  counter reset. Same vote guards charging-detail segments.
- README version line updated (was stale at 0.4.8).

## v0.4.16 (2026-12-28) — Chowkidar FAIL fix: reference + split coverage
versionCode 28. No internet permission, no new permissions. Every
existing option, setting and history kept. 201 unit tests pass
(2 new V0416 probes, each failed on 0.4.15 logic first; 0.4.15
was never delivered — Chowkidar FAILed it, this replaces it).
TESTKEY signed build; sign with your own key before installing
over an own-key build. Not phone-tested by Muse.

- Fix: a stale opposite-state sample could poison the period
  counter reference (capacity unknown): 2000 mAh at 80% while
  charging derived a 2500 mAh reference, so a sane flat 75 mAh
  drop read "3.0% (75 mAh)" instead of 1.0%. Only the period's
  own samples set the reference now.
- Fix: charging-detail fallback split invented a pct-share
  split on partial level coverage when the counter was
  missing, while the same data with a sane counter read null.
  The fallback split now needs level coverage (flat history
  still splits by time share).

## v0.4.15 (2026-12-28) — Chowkidar 3-hole fix
versionCode 27. No internet permission, no new permissions. Every
existing option, setting and history kept. 199 unit tests pass
(3 new V0415 probes, each failed on 0.4.14 logic first).
TESTKEY signed build; sign with your own key before installing
over an own-key build. Not phone-tested by Muse.

- Fix: flat history charging split read 0/0 mAh beside a sane
  direct gain of 1500 mAh — flat 0 mAh counter segments counted
  as evidence and blocked the split. The measured gain now
  splits by level-% share (time share when level never moved).
- Fix: capacity unknown Used pair read "0.0% (75 mAh)" on a flat
  level with a sane counter drop — % came from level only while
  mAh came from the counter. Sane counter segments now add
  counter-implied % against one period reference (earliest
  counter/level pair, so a counter reset cannot distort the
  next segment's reference); fallback segments keep level %.
- Fix: history covering half the charging session summed its
  partial segment mAh as the gained total beside the full
  gained %. The segment sum is the total only when segment
  level gain covers the session gained % (+-1% coarseness);
  otherwise gained/split read honestly null, unless a sane
  direct gain covers the session (split then stays null when
  the unobserved part's screen state is unknown).

## v0.4.14 (2026-12-28) — Chowkidar FAIL fix round 2: unknown-capacity guard
versionCode 26. No internet permission, no new permissions. Every
existing option, setting and history kept. 196 unit tests pass
(3 new V0414 probes, each failed on 0.4.13 logic first).
TESTKEY signed build; sign with your own key before installing
over an own-key build. Not phone-tested by Muse.

- Fix: the charge-counter glitch guard switched off when
  capacity/design capacity was unknown (0), so a counter reset
  read as real usage: Used "2.0% (2075 mAh)" for a 2% drop, a
  stuck counter read 85 mAh beside 4.0%, and charging detail
  accepted a 6000 mAh gain for +20% (split 3000/3000) and a
  +2000 mAh glitch segment. The guard now derives its
  reference from counter/level (segment start, like discharge
  periods since v0.4.12); with no derivable reference the
  segment falls back to level % and mAh reads honestly null
  instead of a partial or glitch sum. Sane counter data with
  unknown capacity still counts.
- Fix: charging-detail screen split could sum to more than
  the gained mAh (partial sane segment 600 mAh + missing
  segment's design-implied 750 = 1350 beside a measured
  1200 mAh gain on a degraded battery). The split now sums
  to the measured direct gain, keeping segment proportions.
  A stuck or non-finite direct gain is no longer evidence.

## v0.4.13 (2026-12-28) — Chowkidar FAIL fix: health range + mAh pairs
versionCode 25. No internet permission, no new permissions. Every
existing option, setting and history kept. 193 unit tests pass
(4 new V0413 probes, each failed on 0.4.12 logic first).
TESTKEY signed build; sign with your own key before installing
over an own-key build. Not phone-tested by Muse.

- Fix: health range did not contain its centre above 110%.
  Three agreeing sessions implying 120% health showed a
  110-110% range because the range bounds still clamped at
  110 while health % itself clamps at 130. Both range paths
  (weighted estimate + points text) now use the same 130
  bound, so the range always contains the centre.
- Fix: Used % and mAh disagreed. A missing/glitch counter
  segment added its level % to Used but not its
  level-implied mAh, so the pair read "4.0% (75 mAh)" when
  the implied total was 300 mAh. Fallback mAh now joins the
  screen split and total; capacity unknown reads honestly
  null instead of partial, and no counter evidence at all
  still invents nothing.
- Fix: charging detail screen split read null/null mAh when
  the mid-session sample had no counter, even with a sane
  direct counter gain (e.g. 1500 mAh). The measured gain now
  splits by the segments' level-% share (time share if the
  level never moved) and sums to the measured gain, not a
  design-implied number. A glitch direct gain is still not
  evidence.
- Fix: session mAh sanity was skipped under 5% gain, so
  300 mAh over a displayed +2% (implying a >=10000 mAh
  battery) beat a sane integrated estimate; sanity now
  applies with +-1% level-coarseness allowance. A NaN or
  infinite integrated estimate can no longer become the
  session charge.
- build.sh signing comment corrected: shipped APK verifies
  v2+v3 (apksigner auto-skips v1 at minSdk 26), not v1+v2+v3.

## v0.4.12 (2026-12-27) — Deep re-audit fix: counter fallbacks + period
versionCode 24. No internet permission, no new permissions. Every
existing option, setting and history kept. 189 unit tests pass
(10 new V0412 probes, each failed on 0.4.11 logic first).
TESTKEY signed build; sign with your own key before installing
over an own-key build. Not phone-tested by Muse.

- Fix: Used/screen split lost whole segments. A missing-counter
  segment counted 0% whenever another segment had counter data;
  a counter reset in the wrong direction (rising while
  discharging) or a stuck counter also counted 0. All three now
  fall back to level % for that segment. Capacity unknown no
  longer leaves Used on "measuring" — level % answers.
- Fix: charging detail dropped sparse segments over 30 minutes
  (screen split read 0/0 on a 2h screen-off charge) and counted
  counter-reset segments as 0 mAh. Long gaps now split with the
  same 30m screen-on cap fraction as the notification; bad
  segments fall back to level-implied mAh when real counter
  evidence exists (still honestly null with no counter at all).
- Fix: session mAh no longer picks the candidate "closest to
  design capacity" (that pushed degraded batteries toward 100%
  health). Direct plug-to-unplug counter delta wins, then
  scaled partial coverage, then raw partial delta.
- Fix: discharge health candidates never formed when design
  capacity was unknown at low level (glitch-guard reference was
  the remaining counter). Reference is now counter/level, same
  as discharge periods.
- Fix: a missed charge sampled in 1% steps (plugged
  not-charging / status lag, 64->65->66->67) never reset the
  Used period. Cumulative against-direction movement of 2%+
  now resets it; the screenshot case (69% -> 65%) is unchanged.
- Fix: health % display clamped at 40% hid a real degraded
  battery; est. total screen-on/charge mixed idle drop into
  its denominator and read about half. Both corrected.
- Fix: cold-cache main-thread addSample/addSession/upsertCharger
  could overwrite history/sessions/chargers with a single item
  before preload finished (e.g. renaming a charger fast). They
  queue on the IO thread instead.
- Fix: window bars were styled before setContentView (launch
  crash class on some phones); now after, guarded. Recent-colour
  swatches 44dp -> 48dp touch target. "Precise level" renamed
  "Counter level", 1 decimal, labelled counter/capacity est.

## v0.4.11 (2026-12-27) — Audit fix: Used/screen split + counter guards
versionCode 23. No internet permission, no new permissions. Every
existing option, setting and history kept. 179 unit tests pass
(8 new V0411). TESTKEY signed build; sign with your own key before
installing over an own-key build. Not phone-tested by Muse.

- Fix (screenshot): notification Used 36.9% in 6h20m an hour after
  charging to 69% (now 65%). The stored period start was trusted
  blindly; a charge/unplug flip missed while the service was dead
  left a stale period spanning the charge. Period start is now
  validated against history: a charge event after the stored start
  (opposite-state samples, or a 2%+ level jump when the charge was
  never sampled) resets the period, so Used reads ~4% in ~1h.
- Fix: screen-off drain read 0.0% with all drain on screen-on
  (15.3%/h). Screen-on time caps a long gap segment at 30m but
  its drain was uncapped and all attributed screen-on. Drain now
  splits with the same fraction as time; opposite-state segments
  no longer count in the period at all.
- Fix: shared counter-glitch guard now covers every counter path.
  periodStats (Used/screen split), chargingDetail, sessionChargeMah
  and dischargePeriods previously summed raw counter deltas, so one
  counter reset inflated mAh/% (probe: 2075 mAh shown for a 75 mAh
  segment). Glitch segments drop and fall back to level %.
- Fix: backup export is an allowlist (exactly the import keys).
  The old denylist exported unknown/future keys, which import then
  rejected — our own backup would not restore.
- Fix: backup import reads at most 16M chars (a huge picked file
  could OOM the import); export no longer toasts success when the
  output stream could not be opened.
- Fix: Battery.snapshot is synchronized (counter-delta baselines
  were mutated from main + IO threads); MainActivity declares
  windowSoftInputMode=adjustResize so the keyboard cannot cover
  dialog inputs.

## v0.4.10 (2026-12-27) — Dock nav bar wapas
versionCode 22. No internet permission, no new permissions. Every
existing option, setting and history kept. TESTKEY signed build;
sign with your own key before installing over an own-key build.
Not phone-tested by Muse.

- Fix: bottom dock icons/labels, dash and glow were hidden under
  the dock surface. The surface carries elevation for its shadow,
  which draws it above plain siblings; glow and tab row now carry
  a higher translationZ, so the nav bar shows again with the same
  shadow and glow spill.

## v0.4.9 (2026-12-27) — Health bina Shizuku + MiraSoft font + dock glow
versionCode 21. No internet permission, no new permissions. Every
existing option, setting and history kept. 171 unit tests pass
(14 new V049). TESTKEY signed build; sign with your own key before
installing over an own-key build. Not phone-tested by Muse.

- Battery health without Shizuku, from three sources: charging
  sessions (20%+), discharge runs (20%+ counter drop / level drop,
  glitch segments dropped by the shared counter guard), and the
  charge counter at 100% (highest weight). Bigger spans weigh more
  (weighted median). One source alone never sets health — Learning
  until 2+ sources. Suspect results (under 60% or over 110% of
  design) need 3 agreeing sources; bounds 30-130% of design.
- Voltage cross-check: rest-voltage percent vs level down-weights
  or rejects a candidate on mismatch. Whole-volts devices (OPPO)
  skip the check, labelled "skipped — device reports whole volts".
  Samples now store voltage (history mv/vc, backup-validated).
- Health card + Passport show confidence (Learning / Estimated /
  Verified), source count with breakdown, tight est. range and the
  voltage-check label. All values labelled estimates.
- MiraSoft Rounded is now the only font (regular/medium/semibold/
  bold, same files as MiraHz). Old fonts removed everywhere,
  including label/mono places (MiraSoft by weight). Crash-safe
  fallback to the system font. OFL licence bundled at
  assets/licenses/OFL-MiraSoft.txt (same file/place as MiraHz).
- Full-charge counter cluster uses a true median for every size:
  a 2-sample cluster averages the pair instead of taking the max,
  so one high glitch sample cannot inflate capacity/health.
- Dock matches the NEW MiraHz reference (MainScreen MiraDock):
  no filled pill, 26x5dp accent dash centred over the selected
  tab just above the dock top edge (88dp container, dash y=6dp,
  72dp dock at the bottom), tilted elliptical glow centred on
  the selected icon (y=46dp) spilling outside the dock and
  fading out, never hard-clipped (clipChildren=false). Glow
  alpha 0.34 light / 0.42 dark, radial stops 0 / 0.55 (x0.45) /
  1, radiusX 74dp, tilt -8 degrees, scaleY 0.58. Dash + glow
  slide together; selected colour lerp(accentReadable, accent,
  dark 0.25 / light 0.45); dock shadow 5dp text-colour.

## v0.4.8 (2026-12-26) — Screen on/off %/h
versionCode 20. No internet permission, no new permissions. Every
existing option, setting and history kept. 157 unit tests pass
(4 new V048). Not phone-tested by Muse.

- Notification Screen on/off lines now also show the short %/h rate:
  "Screen on: 3h 42m • 26.3% (1912 mAh) • 7.1%/h" and
  "Screen off: 2h 55m • 12.2% (885 mAh) • 4.2%/h" (screenshot case).
  Same shared value in the in-app current-session card, so app and
  notification read the same. Rate is percent ÷ hours for that split;
  zero/too-short time (<1 min) or missing percent drops the %/h part
  instead of showing a fake or exploded number. Charging-session
  screen rows already showed %/h and are unchanged.

## v0.4.7 (2026-12-26) — MiraHz UI parity fix (audit M1-M30)
versionCode 19. No internet permission, no new permissions. Every
existing option, setting and history kept; notification Used line
and "just now" unchanged. 153 unit tests pass (12 new V047).
Reference re-checked against MiraHz Fix204 v0.9.154: no M1-M30
value changed since the Fix201 audit (only a new settings row in
the same geometry). Not phone-tested by Muse.

Probable bugs listed before building (PLAN_v0.4.7.md): fresh
defaults leaking to existing users, accent index shift, picker
bad-input crash, Sat/Bright/wheel feedback, corrupt Recent,
Dynamic on old Android, Motion-off leaks, sheet handle breaking
dialog layouts, dock/header covering content, switch thumb
geometry, AMOLED contrast, stale ripple accent, new keys missing
from backup, vibration permission, format-string regression,
ordering fixes dropping options, logo invisible on light accent.

- Dock/header (M1-M6): dock 72dp, margins 20/16, padding 7,
  elevation 2 + translationZ 10; tab icon 24, label 10sp marginTop
  2; header margins 20/6, padding 16/10/16, elevation 2 +
  translationZ 10, 38dp accent logo circle (1dp rim, on-accent
  logo), subtitle JetBrains Mono 11sp uppercase ls 0.08 height 18
  marginTop 2. Content clearance recomputed for the new sizes.
- Switches (M7-M9): thumb 30dp centred in 34dp track everywhere
  (Service hero is the normal 70x34 switch); duration by
  Animation Intensity Low 320/Medium 450/High 550, Motion off =
  instant. Jelly stretch/squeeze/blob/squash unchanged.
- Sliders (M10-M11): touch height 56dp, travel inset 18dp, thumb
  ring 1dp, pressed ring 2dp accent. Inside-Circle full-height
  thumb unchanged.
- Colour picker (M12-M17): vertical Sat + Bright 52dp side
  columns (36dp track, thumb radius 18), HEX/RGB/HSB pill tabs
  15sp minHeight 48 gap 8 + value input radius 24 minHeight 48 +
  Copy, bad input rejected in red with no crash and no colour
  change, Recent row max 8 swatches 44x44 radius 14 (tap applies
  to picker), preview pill with hex tap-to-copy marginTop 14,
  root padding 20/16 sheet radius 28, saved quick-picks #ABFF19
  and #0042FF (custom slot, stored preset indices never shift),
  unselected swatch stroke 2dp #33000000, stale centre-dot
  comment removed (selector ring only).
- Settings rows/cards (M18-M20): text marginStart 14, subtitle
  marginTop 3, Permissions icon circle 48dp, group title margins
  24/10/4, card/section titles 18sp bold. Ordering fixed:
  Notifications group title before Unplug summary, Charging
  screen inside Appearance. Diagnostics/About/passport show the
  real installed version. Usage tiles padding 20/12, icon 46dp.
  Data action buttons minHeight 52.
- Sheets (M21-M25): 40x4 drag handle centred marginBottom 14,
  dim 0.45, AMOLED sheet #050505 (Glass keeps same base),
  option rows 56dp radius 20 marginBottom 10 padding 16 label
  16sp check 20sp, title 20sp bold padding 20, message 16sp,
  Cancel 16sp bold, sheet padding 0/10/8, options scroll padding
  20/10 clip off. One shared style for every dialog.
- Themes/ripple (M26-M30): fresh installs only get Light +
  #ABFF19 + Dynamic off + effects on + vibration off; existing
  installs keep their theme/accent (one-time migration writes
  old effective System/Violet defaults only where never stored).
  Dynamic colours option added (Android 12+ system accent);
  picking any accent turns it off, swatches never greyed.
  AMOLED surfaces MiraHz values: card #0C0C0C, dock/header
  #101010, inner #171717, sheet #050505, text #EDEDED, muted
  #A6A6A6. Effects options: Motion on/off, Animation intensity
  Low/Medium/High (dock slide 160/270/380), Vibration on/off
  (view haptics, no new permission). Ripple = accent at 18%
  alpha, mask radius = element radius, inside tapped element.
- New keys dynamic_colours, motion_on, animation_intensity,
  vibration_on, recent_colours, v047_defaults_done are
  backup-allowlisted and validated; old backups still restore.
  Glass stays optional, default off, geometry unchanged.
- Chowkidar pre-delivery fixes (same v0.4.7/vc19): backup restore
  no longer clamps custom/quick-pick accent index 9 down to 8
  Violet (import clamp count 9 -> 10), and animation_intensity
  arriving as Long in a backup is now normalized to Int like every
  other Int-read key (no ClassCast on read). Regression tests added.

## v0.4.6 (2026-12-25) — passport crash fix
versionCode 18. No internet permission, no new permissions, no option
or backup key changed. 141 unit tests pass (3 new V046).

- Fixed crash opening Battery Passport:
  FormatFlagsConversionMismatchException (Conversion = h) from
  "80% health in about %.0f months (est.)".format(...) — the literal
  % was not escaped. Line now built by Logic.months80Text with %%.
- Audited every .format() string receiver in the app (83 receivers):
  flag/conversion compatibility, precision, argument count, and
  templates inside format strings. Two template spots hardened to %s
  (charging screen plugged label, prediction confidence).
- Audit also found the running-percent card showing a literal
  "%.0f%%" (Kotlin formats only the last literal of a concatenation);
  fixed.
- New V046Test runs the same audit over the source tree, so an
  unescaped literal % fails tests instead of crashing on the phone.
  tools/format_audit.py included for manual runs.
- Stale version labels updated (About/share report now 0.4.6).

## v0.4.5 (2026-12-25) — battery-health article improvements + new features
versionCode 17. No internet permission, no new permissions. Every
existing option kept; new keys alert_limit80_on (default off),
calibration_reminder_on (default on), calibration_last_ms and
shutdown_log are backup-allowlisted + type-normalized, old backups
restore. 138 unit tests pass (8 new V045).

- Health confidence range (est. range + session count) and health
  trend (%/month) beside the health estimate; capacity-over-time
  graph kept. Extreme-temperature sessions (peak under 15C or over
  40C) adjusted slightly, normal sessions untouched.
- Calibration guide in History & health (3-5% then uninterrupted
  100%, honest "does not restore capacity"), last-calibration date,
  Mark done, reminder notification at most monthly when due (~3
  months), toggle in Alerts.
- Voltage sag test: record resting and load voltage, sag mV +
  internal-resistance estimate + ageing label. Coarse whole-volt
  readings refused instead of fake precision.
- Design capacity source + edit kept and now also in passport.
  Partial cycles: tracked full-cycle equivalent on Home cycles card
  and health card (40->70% = 0.30).
- Warning signs card rows (health under 80%, heat, standby drain,
  cycles, shutdowns) + possible sudden-shutdown/restart log recorded
  on boot (labelled possible; normal restart can look the same).
- Battery age estimate from cycles/health, 80%-health prediction
  (trend slope first, else labelled cycle wear model), overnight
  self-discharge estimate from idle drain.
- Charge heat label per charger in Smart (cool/warm/hot/very hot).
- 80% charge-limit reminder alert (default OFF, once per charge).
- Battery passport updated: health range/trend, design source, real
  cycles + source, age estimate, 80% prediction, calibration date;
  share/PDF/copy carry the same lines.

## v0.4.4 (2026-12-25) — real charge cycles
versionCode 16. No internet permission, no new permissions, no option
or backup key changed. 130 unit tests pass.

- Charge cycles card on Home (big number) + Health row. Source chain:
  system EXTRA_CYCLE_COUNT (Android 14+) first, then Shizuku
  `dumpsys battery` cycle count (read-only, cached 10 min), then
  MiraVolt tracked estimate. Source label shown: System / Shizuku /
  Estimated.

## v0.4.3 (2026-12-25) — notification Used line
versionCode 15. No internet permission, no new permissions, no option
or backup key changed. 126 unit tests pass.

- Monitor notification collapsed line: precise estimate percent
  (79.54% est.) removed. Now plain level, state, time left at the
  period-average drain rate, and Used X% (mAh) in Yh Zm; charging
  shows Charged +X% in Y. Non-rich notification title also plain level.

## v0.4.2 (2026-12-25) — screenshot fixes
versionCode 14. No internet permission, no new permissions, no option
or backup key changed. 124 unit tests pass.

- Dock always opaque MiraHz surface (Glass on or off); page content no
  longer shows through. Insets listener now sets dockFrame params.
- Remaining bento tile: screen on/off label above, value below, full
  text. Die-by tile title fits.
- Hero/stat chips tinted from their colour/accent instead of fixed
  purple; chip text contrast 4.5:1.
- Jelly switch thumb white when ON in every theme (was dark on light
  accents).
- Content bottom padding 140dp so the last card clears the dock.

## v0.4.1 (2026-12-25) — MiraHz exact UI + Bento Home + 5 features
versionCode 13. No internet permission, no new permissions. Violet
identity/icon unchanged, Glass still optional default off. Options
audit vs v0.4.0: no setting/backup key missing, old backups restore;
new keys alert_die_by_on / alert_die_by_hours (backup allowlist +
normalize). Fonts Space Grotesk + JetBrains Mono (SIL OFL 1.1).

- Dock: filled accent pill removed. MiraHz radial glow (r52dp,
  rotate -16, scale 1.45x0.78, Light alpha 0x40/0x1A, Dark/AMOLED
  0x70/0x2D), 28x5dp indicator slides with jelly stretch Overshoot
  1.4, radius 36dp, height 68dp, glow spill unclipped. Header 36dp.
- Settings rows 76dp min, padding 20/16, 52dp icon circle with real
  24dp vector icons, 22dp chevron; group labels JetBrains Mono 11sp
  caps letterSpacing 0.08. Settings sorted into category subpages
  (Appearance, Notifications, Alerts, Battery, General, Permissions,
  Data, Diagnostics, About) opening from below; Service section on
  top with strong accent-blend background, no rim, big jelly switch.
- Jelly switch MiraHz exact: 70x34, thumb 34, +55% stretch / -22%
  squeeze, trailing blob + bridge, Overshoot 2.2, 320/450/550ms,
  landing squash, 2dp rim, OFF card-inner + muted stroke.
- Inside-Circle slider: no thumb shadow, theme rim, outline inactive
  track. Dialogs: shared bottom sheet (top 28dp, bottom 0, opaque,
  light dim, slide-up) incl. Clock/Date pickers. Cards: no accent
  bar, padding 20dp. Segmented: window track + rim, solid accent
  selected pill + rim. Colour wheel 252dp, ring follows finger,
  preview swatch + hex, brightness slider.
- Remaining screen-off time uses last-24h idle estimate (labelled);
  Measuring only when no estimate; absurd rates guarded.
- Home Bento Grid: hero battery ring full-width, half/full tiles
  (remaining + die-by, last 24h, session + temperature, electric
  current, drain + health, prediction, app usage, live). Every
  previous Home stat kept, tap targets unchanged.
- New: calendar heatmap in History (tap day: used/charged/screen
  time), per-app estimated mAh in Screen Time (sums to total est.),
  charger compare graph in Smart (two chargers, curves, legend,
  faster summary), die-by predicted empty time Home card + optional
  Alerts toggle (default OFF, warn hours), battery passport page
  (grade, health, capacity, cycles, age; share/PDF/copy).
- 122 unit tests (10 new in V041Test).

## v0.4.0 (2026-12-25) — MiraHz-style UI restyle
versionCode 12. No internet permission, no new permissions. Icon and
violet identity unchanged. Every existing option, setting and backup
key kept (audit: no label or key missing vs v0.3.7); one new key
accent_custom for the custom wheel colour, old backups still restore.

- **Jelly switches everywhere**: one metaball switch style for every
  switch (Service hero bigger), accent ON track, white thumb that
  stretches mid-travel. Old Android Switch removed.
- **Decluttered grouped Settings** (MiraHz Fix156/157 style): group
  headings, each option its own large rounded card row, pale accent
  icon circle, bold title, grey subtitle/value, chevron. All options
  remain, same order and behaviour.
- **Floating header + dock**: 28dp header, dock selected tab accent
  pill with tilted glow, bold label, ripple inside the tab.
- **Cards**: 24dp radius, Light shadow, Dark/AMOLED stroke separation
  (no shadow blobs), glass style still optional, default off.
- **Accent picker**: round swatches with selected ring, plus round
  colour-wheel custom colour (hue/saturation disc + Inside-Circle
  brightness slider: pill track, full-height white thumb, accent fill).
- **Dialogs**: shared 28dp sheet style, filled accent pill primary
  button; smooth content fade/rise screen transitions (skipped when
  system animations are off), press-pop kept.
- 112 unit tests (5 new: wheel HSV math, slider clamp, custom accent
  backup key, old keys still valid).

## v0.3.7 (2026-12-24) — background data IO + corrupt-row safety
versionCode 11. No internet permission, no new permissions. Icon
unchanged. Settings/history/sessions/chargers preserved; numbers and
behaviour unchanged.

Fix round 2 (Chowkidar FAIL, same v0.3.7): stored-file parsers now
reject non-finite/out-of-range values (NaN/Infinity from e.g. 1e999,
level 999, Hz 9999, negative streak days) with the same strictness
as backup import, so a bad value can no longer break the next save;
all three write drains reset their queued flag in a finally block
and log a failed snapshot instead of silently stopping future
saves. Service OFF tapped while a task is mid-flight now also wins
at the last moment: notification/alert posting re-checks the switch
just before posting (and cancels its own post if OFF raced in),
sampling re-checks before storing, and the monitor service stops
itself if it was created while OFF. A backup restore whose file
write fails now reports that instead of claiming success. Widgets
still show the level while OFF (intended). 107 unit tests.

Fix round (Chowkidar FAIL, same v0.3.7): Service OFF async race
closed — queued notification-refresh, sampling and boot/plug tasks
re-check the Service switch when they run, so turning OFF wins over
work queued just before (no re-posted notification, sample or alert
while OFF). Reset battery stats while OFF only clears the saved
period/session state; the fresh period starts when the service is
turned back ON. If a corrupt file's backup copy cannot be made,
writes to that file abort instead of overwriting the original (new
data stays in memory; a backup restore is blocked with a message
before anything changes). Widget updates use goAsync.

- **No more main-thread history IO**: history (up to 20,000 samples),
  sessions and chargers now load once into an in-memory cache on a
  background thread and save through a single-thread IO queue
  (coalesced, in order, atomic temp-file + rename writes). The
  monitor notification refresh, sampling, boot/plug receiver, widget
  updates and backup/CSV/PDF export-import all run off the main
  thread; the UI rebuilds once when the first load finishes. This
  removes the jank risk from rewriting/parsing the full history on
  the UI thread every notification refresh.
- **One corrupt row no longer loses data**: a bad row in
  history.json / sessions.json / chargers.json is skipped and logged,
  every other row is kept (before, everything after the bad row was
  dropped and the next save overwrote the file). A corrupt file is
  copied to `<file>.corrupt-<timestamp>` (newest 3 kept) before any
  overwrite; a completely unparseable file is backed up the same way
  and loads empty instead of being silently overwritten. Hz-test
  segments and streak days skip bad entries too.
- **Screen Time + Service switch verified** (shipped in v0.3.6):
  per-app tiles with icon, real name, time, percent and share bar,
  ripple inside the tile, unclipped shadow, press-pop on
  release/cancel; big Service Active/Off switch at the top of
  Settings. Small fixes: share-bar track now visible on tiles,
  press-pop also resets on ACTION_OUTSIDE, and the duplicate smaller
  "Background monitoring" switch was removed so Settings has one
  clear Service control. OFF still stops monitoring/notification
  (boot/plug included), persists and is in backup; ON resumes.
- 107 unit tests (16 new: corrupt row in the middle of
  history/sessions/chargers/Hz/streak, wrong-type fields, old-format
  defaults, valid rows parse identically).

## v0.3.6 (2026-12-24) — header padding, Screen Time tiles, Service switch
versionCode 10. No internet permission, no new permissions. Icon
unchanged. Settings/history preserved.

Fix round (Chowkidar notes, same v0.3.6): Service OFF now also guards
app-open processing (no sample/alert when opening the app while OFF)
and cancels already-posted alert notifications, not just the monitor
one; left/right window insets (landscape cutout/side nav bar) applied
to header, dock and content; source ZIP cleaned of .gradle junk.

- **Header no longer merges with the status bar** (Dravion screenshot):
  edge-to-edge window insets now push the floating header below the
  status bar and the dock above the navigation bar on every screen;
  scroll content padding follows the same insets. Charging screen too.
- **App usage shows real app names + icons** instead of package names
  (com.dts.freefiremax -> Free Fire MAX). Android 11+ package
  visibility was hiding other apps; a MAIN/LAUNCHER <queries> intent
  makes launchable apps visible — no QUERY_ALL_PACKAGES permission.
  Rows: 40dp rounded icon, bold name (1 line, ellipsis), stats line
  under it. Home teaser, vampire hunter and Shizuku power rows use the
  same name/icon helper; unresolvable packages still fall back to the
  package name with an initial tile.
- **List clears the dock**: bottom content padding raised to dock
  height + margin + nav inset, clipToPadding off, so the last row is
  fully visible on every scroll screen.
- **Audit pass** (UI/UX Pro skill): emoji removed from card titles
  (Overnight prediction, charger, streak, warning flag), label/value
  rows ellipsize instead of crowding, usage/vampire/teaser rows 56dp
  with consistent 12dp icon gap. Contrast/48dp/themes unchanged from
  the v0.3.4 verified palette.
- **Screen Time Today, sab apps**: every app with foreground time today
  (no top-15 cut; first 20 tiles + "Show all N apps" button), MiraHz
  App-List style tiles in MiraVolt violet-plum — icon left, name +
  launches, right time + percent of total, share progress bar, summary
  total at top. Ripple clipped inside the rounded tile only, tile
  shadow visible and unclipped, press-and-hold dips (0.97) and pops
  back with overshoot on release (never sticks; respects system
  animations-off). Same press feel on choice rows and dashboard cards.
- **Service switch at the top of Settings**: large, clearly visible
  switch (76dp row, accent ON / muted OFF) labelled "Service Active" /
  "Service Off", tapping the row or the switch
  toggles it, and the state always shows the real monitoring state. OFF stops background monitoring and the
  notification, boot/plug events respect it, data/settings stay safe;
  ON resumes immediately. Persisted (default ON, existing users
  unchanged), included in backup export/import, restored state applies
  at once.
- 91 unit tests (share-percent zero-total safety, service switch
  matrix, backup key validation, insets, app-name fallback).

## v0.3.5 (2026-12-24) — notification fixes + full settings
versionCode 9. No internet permission, no new permissions. Icon
unchanged. Settings/history preserved; all new settings in backup.

Fix round (Chowkidar FAIL, same version): "Battery was replaced on"
now uses an original rounded theme-aware date picker (day/month/year
steppers, Clear/OK/Cancel) instead of the square white platform
dialog — no unstyled dialog left in the app. Drain counter glitch
guard: a charge-counter drop beyond level drop + 3% is ignored in
favour of the level drop, in both drainStats and the 24h idle
estimate (a 7000→100 mAh counter crash at 80→78% now reads 2%/h,
not 92%/h; regression test added).
Fix round 2 (Chowkidar FAIL, same version): backup restore crash
fixed — "Battery was replaced on" Clear value 0 came back from JSON
as Int and was stored with putInt, crashing the getLong reader; it
now normalizes to Long, and the new Int settings (new session mode,
notification icon/appearance/refresh) normalize to Int. All numeric
backup keys audited by reader type, regression test added
(84 tests total). APKToolM source ZIP rebuilt without build/ entries.

- **Notification comparison fixes**: "Used: -9.2%" double sign fixed;
  idle drain no longer sits on "Measuring" all screen-on period — it
  estimates from the last 24h of screen-off history, labelled "est."
  (notification + Home drain card + Today stats); Deep sleep / Awake
  percent is now the share of screen-off time (was share of the whole
  period, so 10s awake read 0.3%), and under 5 minutes of screen-off
  only the time shows. Deep-sleep clock baselines audited with tests
  (screen-on period = 0 is correct, reboot/missing baseline = Measuring).
- **Notification settings** (Settings > Notification, original):
  icon type (percentage with circle / percentage only / battery icon /
  app icon — drawn status-bar icon updates with level), refresh rate
  5s/15s/30s/1m, appearance High priority / Default / Minimal (own
  silent channels + priority), show on secure lockscreen, force keep
  on top (periodic re-post, battery note), don't update when screen
  is off (default ON), Show Active/Idle, screen and Awake/Deep sleep
  stats toggles, system notification settings row. Rich details ON
  by default as before.
- **Battery settings**: Reset battery stats (confirm; current period
  and active session restart, history kept), Design capacity row,
  Battery was replaced on (date picker, Not set, age shown on the
  health card), New session after charging (After every charge /
  Only full charge / Never — session saving follows it), Dual-cell
  battery toggle (default OFF, warning; current + capacity doubled),
  Battery cells in series toggle (default OFF, warning; voltage over
  7V halved).
- **General settings**: Select language (English; more languages in a
  future update — no fake options), Permission manager, Data
  management (backup/CSV/report/PDF), Reconfigure the app (confirm,
  guided setup again, data kept), Close after 5 minutes inactivity
  (UI only, measuring continues), Exclude from recents, Start
  measuring after boot (boot receiver respects it).
- **Permission manager page**: battery optimization status + system
  settings, "Time the app was running" last-24h estimate from samples,
  manual brand steps (OPPO/realme/OnePlus, Samsung, Xiaomi, Pixel,
  other), Allow notifications, Usage access, and Display over other
  apps / Notification access / Bluetooth rows honestly marked
  "Not needed yet" — MiraVolt declares none of those permissions.
- 84 unit tests. Phone test pending.

## v0.3.4 (2026-12-24) — rounded polish + health measurement
versionCode 8. No internet permission. Icon unchanged. Settings preserved.

- **Everything rounded (Google/Material style, original implementation)**:
  clock picker is now a 28dp rounded theme-aware dialog with pill AM/PM
  segmented control, rounded hour/minute blocks, pill +/- and Keyboard
  buttons; all app dialogs rounded + themed (no square default Android
  dialog), inputs rounded filled, action buttons pill-shaped, switches
  accent-tinted, capacity range selector is a proper equal-width pill
  segmented control (no more overlapping "LAST MONTH LAST YEAR").
- **Health measurement**: finished session mAh now also derives from
  history charge-counter deltas inside the session window (scaled by
  level coverage), choosing the most reliable value instead of the
  undercounted integrated current — real 20%+ charge sessions can now
  become valid so health shows a number instead of staying on Learning.
  Absurd implied capacities are still rejected (both >130% and <30% of
  design, so sparse undercounts cannot beat a sane integrated estimate).
- **Glass style (new, optional, default OFF)** in Settings > Appearance:
  accent-tinted gradient background, semi-transparent frosted cards with
  a light border (translucency only, no heavy blur). Text contrast
  verified >= 4.5:1 for every accent in Light/Dark/AMOLED. The classic
  look stays the default. Included in backup/restore.
- **Home UI audit fixes** (UI/UX Pro skill): dialog/chip/accent text
  contrast now guaranteed >= 4.5:1 in every accent x theme combination
  (Dark+Olive and Light+Amber dialog buttons fixed), pick-list text
  tinting fixed on dark cards, spacing/type-scale rhythm tidied,
  temperature graph empty state added, glass dock tabs transparent.
- 67 unit tests. Phone test pending.

## v0.3.3 (2026-12-24) — dashboard details + bug fixes + feature gaps
versionCode 7. No internet permission. Icon unchanged (Variant L). Settings
and history preserved. MiraVolt's own design kept; new details only,
nothing removed. All implementations original.

- **Home dashboard details**: Last 24 hours (Used -x% | Charged +y%, time
  labels, legend, level bar), Remaining/Time to full with screen-on vs
  screen-off time left, Current session (used/charged % + mAh, total time,
  screen on/off split bar, charging speed + charger type), Electric
  current (big mA, W + mV, power sparkline), Battery temperature (big
  degC, 24h min-max, sparkline, heat status), App usage teaser (apps
  today, top app, screen time). Cards tap through to existing tabs.
- **Health presentation**: quality word (Excellent/Good/Fair/Poor),
  capacity pill, confidence label (Verified/Estimated/Approximate/
  Learning).
- **Bug fixes**: Drain no longer stuck on "learning" (charge-counter
  fractional drain, lower thresholds, instant current estimate labelled
  est.); Precise level falls back to design capacity when the estimated
  capacity is unreliable; health sessions implying under 60% of design
  are suspect and excluded until 3 agree (no more absurd 42% health
  from one session — shows Learning instead).
- **Feature gaps**: Morning report in Smart (last night used/charged,
  overnight drain), alert quiet hours + volume (Silent/Low/Default),
  PDF report export (Settings > Your data), optional charging screen
  (clock + live values, default off, tap to close), app launches count
  in App usage, small Health/temperature widget (third widget).
- 58 unit tests (11 new). Phone test pending.

## v0.3.2 (2026-12-23) — rich notification + precise level
versionCode 6. No internet permission. Icon unchanged (Variant L). Settings
and history preserved.

- **Rich monitor notification** (Settings > Monitoring, rich details on by
  default, monitor notification choice respected): title "Now: mA (W) -
  temp", collapsed precise level + state + period time. Charging shows
  charged +%/mAh/duration/speed and screen on/off split; discharging shows
  active/idle drain (Measuring until enough data), used split, screen
  on/off split, and deep sleep vs screen-off awake measured from
  elapsedRealtime vs uptimeMillis clock deltas. Missing data is labelled
  Measuring, never faked.
- **Precise level**: decimal percent from charge counter over estimated
  (or design) capacity, labelled estimate, on Home and in the notification;
  hidden when the counter disagrees wildly with the system level.
- **Battery-friendly updates**: notification refreshes at most every 45s,
  sooner only on level/plug/big current/temperature change.
- 46 unit tests (6 new: precise %, period split, sleep split, notification
  text for both states).
- Fix round 1: backup export no longer includes transient period_* state
  (rich-notification period markers). Import rejects unknown keys, so an
  exported period_* key would have made our own backup unrestorable.
  Export filter is now Logic.isExportableSettingKey with a regression test
  (export keys within import allowlist); 47 unit tests.

## v0.3.1 (2026-12-23) — crash fix
versionCode 5. No internet permission. Icon unchanged (Variant L). Settings
and history preserved.

- **Crash fix**: opening the Charge tab while charging crashed with
  UnknownFormatConversionException (Conversion = '\u2192'). The Battery wear
  format string had an unescaped literal % ("28% \u2192 33%"), which the
  formatter read as a conversion. Wear text now built by Logic.wearText()
  with %% escapes. Whole codebase audited: 76 format literals, no other
  bad conversions.
- 40 unit tests (2 new crash-regression tests exercising wearText and every
  format-producing Logic helper).

## v0.3.0 (2026-12-23) — UI/UX upgrade + power graph, heat, deep sleep, report, wide widget
versionCode 4. No internet permission. Icon unchanged (Variant L). Settings
and history preserved; old backups still import.

- **Design system** (DESIGN_PLAN.md): violet-tinted plum neutrals replace the
  old olive-tinted ones in Light/Dark/AMOLED; semantic success/warn/danger
  colours; text contrast verified >= 4.5:1 in all themes. Accent text colour
  is now computed (fixes white text on the light Amber accent).
- **Icons**: dock uses real vector icons (home/history/bolt/spark/sliders);
  ring bolt is drawn, not a glyph; card titles get an accent bar; accent
  swatches are full 48dp touch targets.
- **Power graph (History)**: live watts now stored with each sample; 24h
  power chart with charging shading + peak/average charging and in-use watts.
  CSV export gains a watts column; backup validates watts when present.
- **Heat status (Home)**: Normal/Warm/Hot/Overheating chip with advice next
  to live temperature; dashed Hot 40C line on the temperature chart.
- **Deep sleep (History)**: screen-off share of off-charger time in 24h,
  longest sleep stretch, plain verdict. Gaps over 30 min are not counted.
- **Share battery report** (Settings > Your data): plain-text report via the
  Android share sheet; missing data is stated, never faked.
- **Wide widget**: new 4x2 MiraVolt Battery Wide (level, state, watts,
  temperature + heat label); both widgets now use the violet gradient.
- 38 unit tests (8 new: power stats, heat thresholds, deep sleep, report,
  on-accent contrast, watts validation).

## v0.2.1 (2026-12-23) — English UI, live power fix, charging detail, timeline, health
versionCode 3. No internet permission. Icon unchanged (Variant L).

- **English UI**: all Hindi/Hinglish labels renamed (Chargers, Overnight
  prediction, Background drain, Refresh rate test, Charge streak, Cable test).
- **Live current/power/voltage fix** (OPPO PLG110 diagnostics: raw voltage 3,
  current -1000 uA sentinel): unit normalization (uA/mA, V/mV/uV), sentinel
  rejection, fallback chain CURRENT_NOW -> CURRENT_AVERAGE -> charge-counter
  delta estimate -> energy-counter delta -> Shizuku batteryproperties, all
  labelled by source. Live refresh every 3s on Home/Smart. Diagnostics show
  raw CURRENT_NOW/CURRENT_AVERAGE/CHARGE_COUNTER/ENERGY_COUNTER/EXTRA_VOLTAGE.
- **Prominent charging watts** on Home, Charge tab, cable test and monitor
  notification title (estimated label when from charge-counter delta).
- **Charging detail** (Charge tab): charged %/mAh/duration, charging since,
  screen on/off split (%/mAh/time/%/h/avg mA), battery wear cycles,
  efficiency estimate with variance note, right-now mA, total %/h + avg mA.
- **History timeline**: unified charged/used cards with date/time, % to %,
  +/-%, mAh, wear/efficiency (charging) or screen-on time (discharge),
  range bar, tap for detail.
- **Health upgrades**: last full charge, health % bar, estimated vs design
  capacity, based-on sessions/%/mAh, set design capacity dialog, capacity
  over time chart (Last month/Last year/All, trendline, tap point).
  Health = moving average of last 5 valid sessions (valid = 20%+ charged).
- **Wake-up time picker**: original circular clock dial (tap/drag hour then
  minute, AM/PM toggle, keyboard input, +/- step buttons for TalkBack),
  violet accent, theme-aware. Wake minute now supported.
- **Fix round 1 (Chowkidar FAIL fixes)**: user-set design capacity now
  overrides the device value (clear = device again; invalid/huge dialog
  input rejected without wiping the saved value, 500–20000 both dialogs);
  live refresh is light — 3s updates only live numbers on Home/Smart/Charge
  (no Smart full rebuild, Shizuku extras cached 30s, UsageStats cached 60s,
  Charge tab right-now mA/watts live); corrupt backups fully validated
  before any write (version, settings type+range, every history/session/
  charger row; accent clamped; v1 import clears chargers); health excludes
  sessions implying capacity outside 30–130% of design; efficiency capped
  at 150% and "not reliable yet" under 5% gained (detail + timeline).
  Minors: current unit boundary fixed (15000 uA = 15 mA), genuine 1000 mA
  accepted unless charge counter contradicts it (OPPO sentinel), "~" on
  watts from whole-volts voltage, session mAh prefers charge-counter
  delta, discharge screen-on capped per 30-min gap, clock keyboard error
  hint. Unit tests: 29, all passing.
- **Fix round 2 (Chowkidar B1)**: integer `total_charged_mah`/
  `total_discharged_mah` in a backup are now always stored via putFloat
  (getFloat readers; putInt caused a ClassCastException crash loop);
  Int-read settings arriving as Long normalized to Int. Stricter backup
  validation: version must be exact integer 1/2 ("2"/2.0/2.9 rejected),
  history t/l and session/charger numeric fields must be proper numbers
  (wrong type/fraction rejected, never coerced). Regression test added;
  unit tests: 30, all passing.

## v0.2.0 (2026-12-23) — Smart features
versionCode 2. All v0.1.0 features kept. No internet permission.
Icon unchanged (Variant L: vibrant violet, centred waveform M, small
bolt at leaf position). New Smart tab in the dock (App usage moved
inside Smart). Backup format v2 (adds chargers; v1 backups still import).

### Smart tab — six new features
1. **Charger pehchan** — chargers recognised by fingerprint (plug type +
   voltage + power pattern), rename them (Ghar/Powerbank/…), per-charger
   sessions, avg speed %/h, peak W, avg peak temp, 0–100 rating
   (Learning until 2 sessions), hot/slow "check cable" flags.
2. **Kal subah kitna bachega** — overnight prediction on Home + Smart:
   predicted level at wake-up time (configurable, default 7 AM) from
   learned idle drain, with confidence + charge advice; honest
   not-enough-data state.
3. **Vampire app hunter** — background-activity estimate ranking
   (foreground-service + visible time, last 24h) via Usage Access, plus
   system per-app mAh estimate via Shizuku when granted. Estimates are
   labelled as estimates.
4. **MiraHz 60 vs 120 Hz test** — guided drain test: reads current
   refresh rate (read-only; change it in MiraHz), Start/Stop segments,
   weighted %/h per rate and a plain-language verdict.
5. **Charge habit streak** — daily streak for unplugging in target ±5%
   (target 80/85/90, default 85), current + best streak, optional gentle
   notification (default off).
6. **Cable quality test** — on plug-in, verdict Fast/Normal/Slow from
   observed power, current stability and voltage sag, with reasons;
   saved onto the charger profile. Unknown (never faked) when the
   device does not report current.

Unit tests: 19 (11 v0.1.0 + 8 new SmartLogic tests), all passing.

## v0.1.0 (2026-12-23) — first build
Brand-new battery companion app, Mira family (sibling of MiraHz).
Package `com.miravolt.app`, versionCode 1, minSdk 26, targetSdk 35.
No internet permission. Testkey signed (v2+v3 verified; v1 signature
files present but not required/verified at minSdk 26).

### Home
- Big battery ring, charging state, time-to-full / time-left estimates
- Live current (mA), power (W + Slow/Normal/Fast label), voltage (V/mV),
  temperature, plugged type, system health, technology, charge remaining
- Active (screen-on) vs idle (screen-off) drain %/h — today and since
  unplug, screen-on time since unplug, estimated total screen-on per charge
- Battery health summary card

### History
- 24h battery level chart (charging segments shaded) + 24h temperature chart
- Today stats, 7-day summary (avg daily drain, sessions, charge speed,
  lightest/heaviest day; honest "not enough data yet" state)
- Health: estimated capacity vs design capacity (PowerProfile reflection,
  else user-entered), Learning/Estimated confidence, tracked cycle count

### Charging sessions
- Plug/unplug session logging (manifest receiver + monitor service)
- Duration, % gained, speed %/h, peak W, peak temperature, charge score 0-100
- Unplug summary notification (toggle, default on)

### Usage
- Top apps by screen time today via Usage Access, with permission guide

### Alerts & monitoring
- Charge-reached (default 90%), low-battery (default 20%),
  high-temperature (default 45°C) alerts — once per crossing, no spam
- Background monitoring foreground service (toggle, default on)
- Optional ongoing monitor notification (default off): level, drain,
  charging amps/watts + time-to-full

### Shizuku (optional, read-only)
- Status (not installed / not running / not granted / granted) + grant flow
- Extras screen: `dumpsys battery`/`batteryproperties` fields incl. cycle
  count when the device exposes it, batterystats times and estimated
  per-app/component power use (mAh) via Shizuku UserService
- Hard allow-list of fixed read-only commands; nothing is ever written

### Other
- Home-screen widget (level, state, temperature; tap opens app)
- Settings: Light/Dark/AMOLED/System theme, 9 accent colours
  (default accent: Violet),
  design capacity entry, diagnostics with copy button, about
- Backup/restore JSON + CSV export via file picker
- MiraHz-family UI: cream surfaces, floating header + floating dock
- Icon final (Variant L, Dravion's choice 2026-12-23): vibrant violet
  (#9D4DFF -> #6A00F4 -> #3D0A8F), centred MiraHz waveform M (same M
  design as the MiraHz logo) in cream + small cream bolt at the top-right
  tip of the M, where the leaf sits in the MiraHz logo (no leaf; violet
  chosen so MiraVolt is not confused with MiraHz on the home screen)
- allowBackup=false: battery history/settings stay out of cloud backup

### Known limits
- Health/cycle estimates only count what MiraVolt has observed
- Session peak/score accuracy depends on background monitoring staying alive
  (ColorOS battery restrictions may need "allow background" for MiraVolt)

### Source packages
- `MiraVolt_v0.1.0_Source.zip` — Kotlin/Gradle source + BUILD_INSTRUCTIONS.md
  (Gradle route, build.sh manual route, honest Termux limits, signing notes)
- `MiraVolt_v0.1.0_APKToolM_Source.zip` — decoded smali tree for APKTool M
  on-phone build/sign (testkey v1+v2+v3 on, v4 off; see README_APKTOOLM.txt
  inside). Decoded with Apktool 2.10.0 from the final signed APK;
  rebuild + zipalign + testkey sign round-trip verified.
