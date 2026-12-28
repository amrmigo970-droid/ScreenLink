#!/bin/bash
# ScreenLink APK build. usage: build.sh <versionName> <versionCode>
set -e
cd /workspace/screenlink-src
VN=$1; VC=$2
sed -i "s/android:versionCode=\"[0-9]*\"/android:versionCode=\"$VC\"/; s/android:versionName=\"[^\"]*\"/android:versionName=\"$VN\"/" AndroidManifest.xml
BT=/tmp/sdk/build-tools/34.0.0; JAR=/tmp/sdk/platforms/android-34/android.jar; LIB=/workspace/screenlink-src/libs/core-3.5.3.jar
rm -rf /tmp/b2 && mkdir -p /tmp/b2/gen /tmp/b2/classes /tmp/b2/dex
$BT/aapt2 compile --dir res -o /tmp/b2/res.zip
$BT/aapt2 link -o /tmp/b2/base.apk -I $JAR --manifest AndroidManifest.xml -A assets --java /tmp/b2/gen /tmp/b2/res.zip
/workspace/jdk17/bin/javac -encoding UTF-8 -source 8 -target 8 -bootclasspath $JAR -cp $LIB -d /tmp/b2/classes $(find src -name '*.java') /tmp/b2/gen/com/migo/screenlink/R.java
(cd /tmp/b2/classes && /workspace/jdk17/bin/jar cf /tmp/b2/classes.jar .)
$BT/d8 --lib $JAR --min-api 26 --output /tmp/b2/dex /tmp/b2/classes.jar $LIB
(cd /tmp/b2/dex && zip -q /tmp/b2/base.apk classes.dex)
(cd /tmp/b2 && $BT/zipalign -f 4 base.apk aligned.apk)
$BT/apksigner sign --ks /workspace/screenlink.keystore --ks-key-alias screenlink \
  --ks-pass file:/workspace/screenlink-keystore-password.txt \
  --out /workspace/screenlink-src/ScreenLink-$VN.apk /tmp/b2/aligned.apk
# keep the render rig's resource apk in step with res/
mkdir -p /tmp/build && $BT/aapt2 compile --dir res -o /tmp/build/res.zip && \
  $BT/aapt2 link -o /tmp/build/base.apk -I $JAR --manifest AndroidManifest.xml -A assets --java /tmp/build/gen /tmp/build/res.zip
rm -rf /workspace/robo/gen/com && cp -r /tmp/build/gen/com /workspace/robo/gen/
echo "BUILT ScreenLink-$VN.apk"
$BT/aapt2 dump badging /workspace/screenlink-src/ScreenLink-$VN.apk 2>/dev/null | head -1
