#!/usr/bin/env bash
# Run after :app:assembleRelease -PteamVoiceRuStore=true. Pass paths, never passwords.
set -euo pipefail
umask 077
if [[ $# != 3 ]]; then
    echo "Usage: $0 /path/to/keystore.p12 /path/to/password.txt output.apk" >&2
    exit 2
fi
root=$(cd "$(dirname "$0")/.." && pwd)
tools="${ANDROID_HOME:?Set ANDROID_HOME}/build-tools/35.0.0"
apk="$root/app/build/outputs/apk/release/app-release-unsigned.apk"
expected=7b8820793ea7f43302869bc341817983ee183d6804ba76bf698c60bf91ea4103
[[ -s $1 && -s $2 && ! -e $3 && $3 == *.apk ]] || {
    echo 'Check signing files and choose a new .apk path.' >&2
    exit 2
}

info=$("$tools/aapt" dump badging "$apk")
if [[ "$info" != "package: name='dev.teamvoice.mobile' "* || "$info" == *application-debuggable* ]]; then
    echo 'Expected a non-debuggable dev.teamvoice.mobile APK.' >&2
    exit 1
fi
python3 - "$apk" "$root" <<'PY'
import pathlib, sys, zipfile
root = pathlib.Path(sys.argv[2])
allowed = {"assets/NOTICE.txt": root / "app/src/main/assets/NOTICE.txt"}
for doc in ("privacy.html", "terms.html", "consent.html"):
    allowed["assets/" + doc] = root / "docs" / doc
with zipfile.ZipFile(sys.argv[1]) as apk:
    if sorted(n for n in apk.namelist() if n.startswith("assets/")) != sorted(allowed):
        sys.exit("Unexpected assets in RuStore build")
    for name, source in allowed.items():
        if apk.read(name) != source.read_bytes():
            sys.exit("Unexpected content in " + name)
    if any(n.lower().endswith((".wav", ".ogg", ".mp3", ".p12", ".jks", ".keystore", ".identity"))
           for n in apk.namelist()):
        sys.exit("Private data or recordings in RuStore build")
PY
temp=$(mktemp -d)
trap 'rm -f "$temp/signed.apk"; rmdir "$temp"' EXIT
"$tools/apksigner" sign --ks "$1" --ks-key-alias teamvoice --ks-pass "file:$2" \
    --v4-signing-enabled false --out "$temp/signed.apk" "$apk"
report=$("$tools/apksigner" verify --verbose --print-certs "$temp/signed.apk")
grep -Fxq "Signer #1 certificate SHA-256 digest: $expected" <<<"$report" || {
    echo 'Unexpected release certificate.' >&2
    exit 1
}
"$tools/zipalign" -c -P 16 4 "$temp/signed.apk"
mv "$temp/signed.apk" "$3"
printf '%s\n' "$report"
