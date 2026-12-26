# v0.4.6 crash fix (passport FormatFlagsConversionMismatch)
- [x] Root: "80% health ... %.0f".format -> % h mismatch; fix %% via Logic.months80Text
- [x] Audit all .format string receivers (flags/precision/arg count/templates)
- [x] Harden template-in-format-string spots (ChargingActivity, confidence)
- [x] V046Test: exact line + source-wide format audit that fails on old string
- [x] vc18/0.4.6, tests, rebuild, APK+ZIPs zero build, APKToolM round-trip, changelog
