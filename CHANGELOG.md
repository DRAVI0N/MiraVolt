# MiraVolt changelog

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
