#!/bin/sh
# Builds the call-audio probe without Gradle: aapt2, javac, d8, apksigner (Android SDK build-tools 36, platform 36).
set -e
cd "$(dirname "$0")"
SDK=${ANDROID_HOME:?set ANDROID_HOME}; BT=$SDK/build-tools/36.0.0; AJ=$SDK/platforms/android-36/android.jar
rm -rf out && mkdir -p out/c out/classes out/dex
$BT/aapt2 compile --dir res -o out/c/res.zip
$BT/aapt2 link -I $AJ --manifest AndroidManifest.xml -o out/base.apk --java out/gen out/c/res.zip
javac -source 17 -target 17 -classpath $AJ -d out/classes $(find src out/gen -name '*.java')
$BT/d8 --min-api 33 --lib $AJ --output out/dex $(find out/classes -name '*.class')
cp out/base.apk out/u.apk && (cd out/dex && zip -q ../u.apk classes.dex)
$BT/zipalign -f 4 out/u.apk out/a.apk
[ -f probe.ks ] || keytool -genkeypair -keystore probe.ks -storepass probe123 -keypass probe123 -alias p -keyalg RSA -keysize 2048 -validity 3650 -dname "CN=Call Probe"
$BT/apksigner sign --ks probe.ks --ks-pass pass:probe123 --out out/call-probe.apk out/a.apk
