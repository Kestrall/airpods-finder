#!/bin/bash
# Compile l'APK sans Gradle (SDK : platform android-30 + build-tools 35) puis l'installe si un téléphone est branché.
set -euo pipefail
cd "$(dirname "$0")"
SDK=${ANDROID_HOME:-$HOME/Android/Sdk}
BT=$SDK/build-tools/35.0.0
JAR=$SDK/platforms/android-30/android.jar
rm -rf build && mkdir -p build/classes build/dex
"$BT/aapt2" compile --dir res -o build/res.zip
"$BT/aapt2" link -o build/base.apk -I "$JAR" --manifest AndroidManifest.xml build/res.zip
javac -source 8 -target 8 -nowarn -Xlint:-options -bootclasspath "$JAR" -classpath "$BT/core-lambda-stubs.jar" -d build/classes $(find src -name "*.java")
"$BT/d8" --min-api 26 --lib "$JAR" --output build/dex $(find build/classes -name '*.class')
cp build/base.apk build/unsigned.apk
(cd build/dex && zip -q ../unsigned.apk classes.dex)
"$BT/zipalign" -f 4 build/unsigned.apk build/aligned.apk
KS=${KS:-$HOME/.android/debug.keystore}
[ -f "$KS" ] || keytool -genkeypair -keystore "$KS" -storepass android -keypass android -alias androiddebugkey \
  -keyalg RSA -validity 10000 -dname "CN=Android Debug" >/dev/null
"$BT/apksigner" sign --ks "$KS" --ks-pass pass:android --out trouve-airpods.apk build/aligned.apk
echo "APK : $(pwd)/trouve-airpods.apk"
if adb get-state >/dev/null 2>&1; then
  adb install -r trouve-airpods.apk && adb shell pm grant fr.maison.airpods android.permission.ACCESS_FINE_LOCATION || true
  adb shell am start -n fr.maison.airpods/.MainActivity >/dev/null
fi
