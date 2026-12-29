#!/bin/bash
set -e
ROOT=/workspace/kitchen3d
SDK=$ROOT/sdk
export JAVA_HOME=$ROOT/jdk-17.0.21.1+2
export PATH=$JAVA_HOME/bin:$PATH
BT=$SDK/android-14
PLAT=$SDK/platforms/android-34/android.jar
APP=$ROOT/android
OUT=$ROOT/build
VER=${1:-1}
VERNAME=${2:-1.0}
mkdir -p $APP/assets
cp $ROOT/repo/index.html $APP/assets/index.html
cp $ROOT/repo/manifest.webmanifest $APP/assets/manifest.webmanifest
cp $ROOT/repo/icon.svg $APP/assets/icon.svg
rm -rf $OUT; mkdir -p $OUT/compiled $OUT/gen $OUT/classes $OUT/dex $ROOT/dist
"$BT/aapt2" compile --dir "$APP/res" -o "$OUT/compiled/res.zip"
"$BT/aapt2" link -o "$OUT/base.apk" -I "$PLAT" --manifest "$APP/AndroidManifest.xml" -R "$OUT/compiled/res.zip" -A "$APP/assets" --java "$OUT/gen" --min-sdk-version 24 --target-sdk-version 34 --version-code "$VER" --version-name "$VERNAME" --auto-add-overlay
javac -encoding UTF-8 -source 8 -target 8 -bootclasspath "$PLAT" -classpath "$PLAT" -nowarn -d "$OUT/classes" "$OUT/gen/com/ahmeddahees/kitchen3d/R.java" "$APP/src/com/ahmeddahees/kitchen3d/MainActivity.java"
"$BT/d8" --lib "$PLAT" --min-api 24 --output "$OUT/dex" $(find "$OUT/classes" -name '*.class')
python3 - "$OUT" <<'PY'
import sys, zipfile, shutil
out=sys.argv[1]
shutil.copy(out+'/base.apk', out+'/withdex.apk')
z=zipfile.ZipFile(out+'/withdex.apk','a',zipfile.ZIP_DEFLATED)
z.write(out+'/dex/classes.dex','classes.dex')
z.close()
PY
"$BT/zipalign" -f 4 "$OUT/withdex.apk" "$OUT/aligned.apk"
PW=$(cat "$ROOT/keys/.kspw")
"$BT/apksigner" sign --ks "$ROOT/keys/kitchen3d-release.jks" --ks-pass "pass:$PW" --key-pass "pass:$PW" --out "$ROOT/dist/kitchen3d-v$VER.apk" "$OUT/aligned.apk"
"$BT/apksigner" verify --print-certs "$ROOT/dist/kitchen3d-v$VER.apk" | head -4
ls -la "$ROOT/dist/"
