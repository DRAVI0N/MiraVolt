# MiraVolt v0.4.8 plan — Screen on/off %/h

Request: notification Screen on/off lines mein %/hour bhi, short
form %/h (7.1%/h). Screenshot: on 3h42m 26.3% -> 7.1%/h,
off 2h55m 12.2% -> 4.2%/h.

Done when:
- [x] Notification lines: "Screen on: 3h 42m • 26.3% (1912 mAh) • 7.1%/h"
- [x] App current-session card same shared value (Logic.screenSplitValue)
- [x] Zero/too-short time + missing percent guard (no fake rate)
- [x] Baaki sab same, koi option/key/permission change nahi
- [x] Tests pass (157, 4 new V048), format audit clean
- [x] APK MiraVolt_0.4.8.apk + source ZIP + APKToolM ZIP + changelog
- Signing: recent release (0.4.7) developer key se signed thi; keystore
  file hai par password is build ke paas nahi, isliye ye build testkey
  signed hai — own-key 0.4.7 ke upar install nahi hoga, pehle apni key
  se sign karna hoga ya testkey build pehle uninstall karke lagana hoga.
