#!/bin/bash
set -eu
cd "$(dirname "$0")"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
bt="$ANDROID_HOME/build-tools/35.0.0"
test -s app/libs/icar-sdk.dex || { echo "Missing app/libs/icar-sdk.dex"; exit 1; }
./gradlew :app:assembleGithubRelease
dir=app/build/outputs/apk/github/release
apk=$(python3 -c 'import json,sys;print(json.load(open(sys.argv[1]))["elements"][0]["outputFile"])' "$dir/output-metadata.json")
mkdir -p app/build/outputs/local
out="app/build/outputs/local/${apk%.apk}-iccoa-local.apk"
"$bt/apksigner" sign --ks "$HOME/.android/debug.keystore" --ks-key-alias androiddebugkey --ks-pass pass:android --key-pass pass:android --out "$out" "$dir/$apk"
"$bt/apksigner" verify --verbose "$out" >app/build/outputs/local/verify.log
"$bt/zipalign" -c -P 16 4 "$out"
python3 - "$out" <<'PY'
import sys, zipfile
sdk=open("app/libs/icar-sdk.dex","rb").read()
with zipfile.ZipFile(sys.argv[1]) as z:
    matches=[n for n in z.namelist() if n.startswith('classes') and n.endswith('.dex') and z.read(n)==sdk]
    if len(matches)!=1: raise SystemExit("Expected exactly one ICCOA SDK dex")
    print(sys.argv[1], matches[0])
PY
