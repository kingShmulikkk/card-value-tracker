set -e
cd /home/claude/work/apk; AJ=/usr/lib/android-sdk/platforms/android-23/android.jar; unset JAVA_TOOL_OPTIONS
rm -rf out; mkdir -p out/cls; cp ../card-value-tracker.html assets/index.html
javac -nowarn -source 8 -target 8 -bootclasspath $AJ -d out/cls $(find src -name '*.java') 2>&1 | grep -v -i 'warning\|Picked up' || true
dalvik-exchange --dex --min-sdk-version=26 --output=out/classes.dex out/cls
aapt package -f -M AndroidManifest.xml -S res -A assets -I $AJ -F out/a.apk
(cd out && aapt add a.apk classes.dex >/dev/null)
zipalign -f 4 out/a.apk out/b.apk
[ -f key.jks ] || keytool -genkeypair -keystore key.jks -storepass "$KEYPASS" -keypass "$KEYPASS" -alias app -keyalg RSA -keysize 2048 -validity 20000 -dname "CN=Card value tracker" 2>/dev/null
apksigner sign --ks key.jks --ks-pass env:KEYPASS --out ../card-value-tracker.apk out/b.apk
apksigner verify --verbose ../card-value-tracker.apk | head -5; aapt dump badging ../card-value-tracker.apk | grep -E 'package|sdk|target|launch|label|icon' | head; ls -la ../card-value-tracker.apk
