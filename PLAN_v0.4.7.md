# MiraVolt v0.4.7 — UI parity fix (M1–M30 vs MiraHz)
User approved 2026-12-26: "Plan approve hai, banao".
Reference re-checked: MiraHz Fix204 v0.9.154 vs audit's Fix201 — only UI
change is a new Developer-refresh-rate settings row with the same row
geometry (76dp, 52dp icon, marginStart 14, subtitle marginTop 3).
No M1–M30 value changed. Backup: `backup-pre-v0.4.7-src/`.

## Probable bugs (listed before building, per permanent rules)
1. Fresh defaults (Light + #ABFF19) leaking to existing users who never
   stored theme/accent -> one-time migration materialises old effective
   defaults (system + Violet index 8) for non-fresh installs only;
   fresh = firstInstallTime == lastUpdateTime or empty prefs.
2. Accent index shift breaking stored choices -> indices 0–8 presets and
   9 = custom stay; #ABFF19/#0042FF quick-picks write the custom slot.
3. Custom-slot default change (#ABFF19) changing an existing custom
   user's colour if accent_custom missing -> migration writes Violet.
4. Colour picker bad HEX/RGB/HSB input crashing (parse, overflow,
   NaN, empty) -> pure parser returns null, Apply/input rejected.
5. Sat/Bright vertical sliders + wheel fighting (feedback loops,
   brightness clamp 0.15 hiding true colour) -> one state, refresh()
   only redraws; brightness range 0–1 now, wheel syncs from colour.
6. Recent colours corrupt/duplicated/unbounded -> dedupe, max 8,
   validated opaque ARGB, backup-validated.
7. Dynamic colours: API <31 crash / accent pick not turning it off /
   greyed swatches -> guarded system colour, every accent pick clears
   dynamic, swatches never disabled.
8. Motion OFF still animating (dock, fade, press-pop, switch, sheet)
   or intensity not driving durations -> all gated/mapped centrally.
9. Sheet handle injection breaking AlertDialog layouts (Clock/Date/
   input dialogs) -> guarded traversal, custom pick() sheet, fallback
   to styled dialog; keyboard must still show for inputs.
10. Dock/header bigger geometry covering content / insets double-count
    -> content padding recomputed (top 96->header, bottom dock 72+16).
11. Switch thumb 30 in 34 track: travel/rim/blob geometry off-centre
    or clipped -> thumb centred, travel = width-30, squash kept.
12. AMOLED neutral surfaces breaking contrast / Glass alpha on sheet
    -> contrast tests; sheet #050505 base also under Glass alpha.
13. Ripple accent stale/wrong process (widget/service) -> accent set
    on every Theme.palette(); safe default; 18% alpha, mask radius =
    element radius, inside element only.
14. New settings keys missing from backup allowlist -> export/import
    validation + round-trip tests for every new key.
15. Vibration needing a new permission -> view haptics only, no
    VIBRATE permission added; default off.
16. Format-string crash class returning in new picker text -> V046
    source audit must stay green; no raw % in format receivers.
17. Ordering fixes (Notifications title, Charging screen) dropping or
    duplicating an option -> option inventory diff before/after.
18. Header logo circle: accent fill + tinted logo invisible on light
    accent (#ABFF19) -> logo tint = onAccent, 1dp rim stroke.

## Done when
- [x] M1–M30 each fixed (see CHANGELOG mapping), no option dropped
- [x] Existing theme/accent/settings/history preserved; fresh-only defaults
- [x] v0.4.7 vc19 everywhere; tests all pass incl. new V047Test
- [x] APK testkey v1+v2+v3, no INTERNET; Kotlin ZIP + APKToolM ZIP
      (round-trip rebuild), changelog, output/ + your_files/
- [x] No GitHub push; no phone-test claim
