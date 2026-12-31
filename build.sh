#!/bin/bash
# MiraVolt manual build (aapt2 + kotlinc + d8 + apksigner).
# The Gradle project in this folder is the canonical build; this script is an
# alternative that needs no Gradle/plugin downloads. See BUILD_INSTRUCTIONS.md.
#
# Required tools (all overridable with env vars):
#   JDK_HOME    JDK 17 home          (default: $JAVA_HOME, else java on PATH)
#   KOTLINC     kotlinc binary       (default: kotlinc on PATH)
#   ANDROID_SDK SDK with platforms/android-35 + build-tools/35.0.0
#                                    (default: $ANDROID_HOME / ~/Android/Sdk)
#   TESTKEY_DIR dir with testkey.pk8 + testkey.x509.pem (default: ./testkey)
#   SHIZUKU_DIR dir with api/provider/aidl classes.jar from Shizuku AARs
#                                    (default: ./shizuku-libs)
set -e
cd "$(dirname "$0")"
# Fall back to this project's original build-machine layout only if present.
[ -d "$HOME/workspace/tools/jdk17" ] && : "${JDK_HOME:=$HOME/workspace/tools/jdk17}"
[ -x "$HOME/workspace/tools/kotlinc/bin/kotlinc" ] && : "${KOTLINC:=$HOME/workspace/tools/kotlinc/bin/kotlinc}"
[ -d "$HOME/workspace/tools/android-sdk" ] && : "${ANDROID_SDK:=$HOME/workspace/tools/android-sdk}"
[ -f "$HOME/workspace/tools/android/testkey.pk8" ] && : "${TESTKEY_DIR:=$HOME/workspace/tools/android}"
[ -d "$HOME/workspace/tools/shizuku" ] && : "${SHIZUKU_DIR:=$HOME/workspace/tools/shizuku}"
JDK_HOME=${JDK_HOME:-${JAVA_HOME:-$(dirname "$(dirname "$(command -v java)")")}}
KOTLINC=${KOTLINC:-$(command -v kotlinc)}
ANDROID_SDK=${ANDROID_SDK:-${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}}
TESTKEY_DIR=${TESTKEY_DIR:-./testkey}
SHIZUKU_DIR=${SHIZUKU_DIR:-./shizuku-libs}
SHIZUKU_JARS=$SHIZUKU_DIR/api/classes.jar:$SHIZUKU_DIR/provider/classes.jar:$SHIZUKU_DIR/aidl/classes.jar
export JAVA_HOME=$JDK_HOME
export PATH=$JDK_HOME/bin:$PATH
BT=$ANDROID_SDK/build-tools/35.0.0
AJAR=$ANDROID_SDK/platforms/android-35/android.jar
STDLIB=$(dirname "$(dirname "$KOTLINC")")/lib/kotlin-stdlib.jar
OUT=build/manual
rm -rf $OUT && mkdir -p $OUT/res $OUT/gen $OUT/classes

echo "== aapt2 compile/link =="
find app/src/main/res -type f | while read -r f; do
  $BT/aapt2 compile "$f" -o $OUT/res/
done
sed 's|<manifest |<manifest package="com.miravolt.app" |' \
  app/src/main/AndroidManifest.xml > $OUT/AndroidManifest.xml
$BT/aapt2 link -o $OUT/resources.apk \
  -I $AJAR \
  -A app/src/main/assets \
  --manifest $OUT/AndroidManifest.xml \
  --java $OUT/gen \
  --min-sdk-version 26 --target-sdk-version 35 \
  --version-code 50 --version-name 0.4.38 \
  $OUT/res/*.flat

echo "== aidl =="
mkdir -p $OUT/gen/com/miravolt/app
$BT/aidl -Iapp/src/main/aidl -o$OUT/gen app/src/main/aidl/com/miravolt/app/IRemoteService.aidl

echo "== kotlinc =="
$KOTLINC -classpath $AJAR:$STDLIB:$SHIZUKU_JARS -jvm-target 17 -no-reflect \
  -d $OUT/classes.jar \
  app/src/main/java/com/miravolt/app/*.kt \
  $OUT/gen/com/miravolt/app/R.java \
  $OUT/gen/com/miravolt/app/IRemoteService.java

echo "== javac R.java =="
$JDK_HOME/bin/javac -cp $AJAR -d $OUT/classes $OUT/gen/com/miravolt/app/R.java $OUT/gen/com/miravolt/app/IRemoteService.java
(cd $OUT/classes && $JDK_HOME/bin/jar uf ../classes.jar .)

echo "== d8 =="
$BT/d8 --min-api 26 --lib $AJAR --output $OUT $OUT/classes.jar $STDLIB \
  $SHIZUKU_DIR/api/classes.jar $SHIZUKU_DIR/provider/classes.jar $SHIZUKU_DIR/aidl/classes.jar

echo "== package + align + sign (testkey v2+v3; v1 auto-skipped at minSdk 26, v4 off) =="
cp $OUT/resources.apk $OUT/unsigned.apk
(cd $OUT && zip -q unsigned.apk classes.dex)
$BT/zipalign -f 4 $OUT/unsigned.apk $OUT/aligned.apk
$BT/apksigner sign \
  --key $TESTKEY_DIR/testkey.pk8 --cert $TESTKEY_DIR/testkey.x509.pem \
  --v1-signing-enabled true --v2-signing-enabled true \
  --v3-signing-enabled true --v4-signing-enabled false \
  --out $OUT/MiraVolt_0.4.38.apk $OUT/aligned.apk
$BT/apksigner verify --verbose $OUT/MiraVolt_0.4.38.apk
ls -lh $OUT/MiraVolt_0.4.38.apk
