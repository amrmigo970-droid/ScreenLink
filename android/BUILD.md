# Building ScreenLink

ScreenLink is a plain Android app with no Gradle and no third-party libraries beyond one jar
(`libs/core-3.5.3.jar`, ZXing core, used for the QR code). The build is a handful of SDK
commands, so it works offline once the SDK is on the machine.

## What you need

- JDK 17
- Android SDK, platform `android-34` (`android.jar`)
- Android SDK build-tools `34.0.0` (`aapt2`, `d8`, `zipalign`, `apksigner`)

## Build

```sh
JAR=/path/to/android-sdk/platforms/android-34/android.jar
BT=/path/to/android-sdk/build-tools/34.0.0
LIB=libs/core-3.5.3.jar

rm -rf build && mkdir -p build/gen build/classes build/dex

$BT/aapt2 compile --dir res -o build/res.zip
$BT/aapt2 link -o build/base.apk -I $JAR --manifest AndroidManifest.xml \
    -A assets --java build/gen build/res.zip

javac -encoding UTF-8 -source 8 -target 8 -bootclasspath $JAR -cp $LIB \
    -d build/classes $(find src -name '*.java') build/gen/com/migo/screenlink/R.java

(cd build/classes && jar cf ../classes.jar .)
$BT/d8 --lib $JAR --min-api 26 --output build/dex build/classes.jar $LIB
(cd build/dex && zip -q ../base.apk classes.dex)
(cd build && $BT/zipalign -f 4 base.apk aligned.apk)
```

## Sign

`aligned.apk` is unsigned. Sign it with your own key:

```sh
keytool -genkeypair -keystore my.keystore -alias screenlink -keyalg RSA -keysize 2048 \
    -validity 10000 -storepass changeit -keypass changeit -dname "CN=ScreenLink"
$BT/apksigner sign --ks my.keystore --ks-key-alias screenlink \
    --ks-pass pass:changeit --out ScreenLink.apk build/aligned.apk
```

The release APKs published here are signed with the author's own key, which is not in this
repository, so an APK you build yourself will not upgrade over a published one - uninstall
first, or change the package name.

`build.sh` in this folder is the exact script the release APKs are built with; point its
`JAR`, `BT`, `LIB` and keystore paths at your own machine.

## Notes

- `minSdkVersion` is 26 and `targetSdkVersion` is 34.
- The phone talks to the companion PC program over plain HTTP on your local network, so the
  app declares cleartext traffic.
- The Control tab drives the PC's mouse and keyboard through a socket. Phone-side input the PC
  sends back uses an accessibility service, which the user enables once in Android settings.
