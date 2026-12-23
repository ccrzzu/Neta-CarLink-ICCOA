#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
bt="$ANDROID_HOME/build-tools/35.0.0"
output=app/build/iccoa17
sdk_files=()
for n in $(seq 2 15); do
    f=".iccoa17/classes$n.dex"
    [[ -s "$f" ]] || { echo "Missing $f"; exit 1; }
    sdk_files+=("$f")
done
keys="$HOME/.android/neta-carlink-iccoa"
fingerprint=37ee17de77aea6f81aed84b36ba7a66adc405ef467f54f8063b9bcfc3e870924
[[ -s "$keys/release.p12" && -s "$keys/password" ]] || { echo "Restore the release key and password in $keys"; exit 1; }
./gradlew :app:assembleGithubRelease
dir=$output/outputs/apk/github/release
apk=$(python3 -c 'import json,sys;print(json.load(open(sys.argv[1]))["elements"][0]["outputFile"])' "$dir/output-metadata.json")
dest=$output/outputs/release
mkdir -p "$dest"
tmp=$(mktemp -d "$dest/.sign-XXXXXXXX")
trap 'rm -r "$tmp"' EXIT
out="$tmp/signed.apk"
"$bt/apksigner" sign --ks "$keys/release.p12" --ks-key-alias neta-carlink \
    --ks-pass "file:$keys/password" --v4-signing-enabled false --out "$out" "$dir/$apk"
"$bt/apksigner" verify --verbose --print-certs "$out" > "$tmp/verify.log"
grep -Fx "Signer #1 certificate SHA-256 digest: $fingerprint" "$tmp/verify.log"
grep -Fx "Number of signers: 1" "$tmp/verify.log"
version=$(python3 -c 'import json,sys;print(json.load(open(sys.argv[1]))["elements"][0]["versionName"])' "$dir/output-metadata.json")
"$bt/zipalign" -c -P 16 4 "$out"
python3 - "$out" "${sdk_files[@]}" <<'PY'
import sys, zipfile
targets=[(path, open(path,"rb").read()) for path in sys.argv[2:]]
with zipfile.ZipFile(sys.argv[1]) as z:
    dex={n: z.read(n) for n in z.namelist() if n.startswith('classes') and n.endswith('.dex')}
    for path, data in targets:
        matches=[n for n, raw in dex.items() if raw==data]
        if len(matches)!=1:
            raise SystemExit(f"Expected exactly one copy of {path} in {sys.argv[1]}, found {matches}")
    print(sys.argv[1], "verified", len(targets), "ICCOA DEX")
PY
final="$dest/Neta-CarLink-ICCOA-v$version.apk"
mv "$out" "$final"
echo "$final"
