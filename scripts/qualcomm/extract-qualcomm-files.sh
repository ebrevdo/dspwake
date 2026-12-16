#!/bin/sh
# Copies the Qualcomm files DspWake's Qualcomm backend needs into the library, before building.
# Run it on your computer, from anywhere:
#
#   sh scripts/qualcomm/extract-qualcomm-files.sh <VoiceActivation-5.0.apk> [QualcommVoiceAssist-6.1.3.apk]
#
# Extracts and checks (SHA-256) into dspwake/src/main/assets/dspwake/qualcomm/:
#   default.lm   from com.qualcomm.qti.sva 5.0             (assets/default.lm)
# Optional for phones that need the Voice Assist converter instead of SML v3 extraction:
#   codec.dex    from com.quicinc.voice.activation 6.1.3   (classes.dex)
#   lib/*.so     from that same APK                        (lib/arm64-v8a/)
# Needs: unzip, and sha256sum or shasum.
set -e

SVA_APK="$1"
QVA_APK="$2"
if [ "$#" -lt 1 ] || [ "$#" -gt 2 ] || [ -z "$SVA_APK" ]; then sed -n '2,13p' "$0"; exit 2; fi

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
DEST="$ROOT/dspwake/src/main/assets/dspwake/qualcomm"

FILES="default.lm:$SVA_APK:assets/default.lm:6444e99f5442ce5ee0dcf0dde96850255130180aeb00b4dc3b77bfa601b01ccd"
if [ "$#" -eq 2 ]; then
  FILES="$FILES
codec.dex:$QVA_APK:classes.dex:9d241b2017e10e78e83325f54c8363c0cee31a85dea6e4f5adc05f6988699be5
lib/libtensorflowlite_c.so:$QVA_APK:lib/arm64-v8a/libtensorflowlite_c.so:e0ee5e63a62b44730bdbbce620b73642f17c2b989a8eebb442d2ffe47c99a61d
lib/libVoiceSdk.so:$QVA_APK:lib/arm64-v8a/libVoiceSdk.so:011c68c4d00916ddd7fb70271da228f5266dc59155cd3798a4550cd5d5696f6d
lib/libeai_floating.so:$QVA_APK:lib/arm64-v8a/libeai_floating.so:5744a3cf0ab7a262277fa10ebb50b12b0f16010f860e17e6c4478c024d20b683
lib/libqvasml.so:$QVA_APK:lib/arm64-v8a/libqvasml.so:f6c2a99e301ad63046c80681f72f475f6ace4a4b49e1ec0b2ce7bfd2e3881d77
lib/libqvapdk.so:$QVA_APK:lib/arm64-v8a/libqvapdk.so:eaf0351d37b5d5108dcecb54f694112b5720d05212390e8c54c3315f0f6c18b3
lib/libqvapdkxs.so:$QVA_APK:lib/arm64-v8a/libqvapdkxs.so:85796c9f06a465f2abac401cbabe6eb0d6fb9a4425273abfa99cdd59793bc499
lib/libqvauv.so:$QVA_APK:lib/arm64-v8a/libqvauv.so:96394fdf0ff3006680ee2f8ce70fe81361d156348e9ec9d022ee6ea4df052410
lib/libqvajni.so:$QVA_APK:lib/arm64-v8a/libqvajni.so:79e46e4c14ed07817bd5e8c96124bdeba8fa74f5ecf904b247b8a905ad7de9c4"
fi

sha() { if command -v sha256sum >/dev/null; then sha256sum "$1" | cut -d' ' -f1; else shasum -a 256 "$1" | cut -d' ' -f1; fi; }
fail() { echo "ERROR: $*" >&2; rm -rf "$DEST.new"; exit 1; }

[ -f "$SVA_APK" ] || fail "no existe $SVA_APK"
[ "$#" -eq 1 ] || [ -f "$QVA_APK" ] || fail "no existe $QVA_APK"
rm -rf "$DEST.new"; mkdir -p "$DEST.new/lib"

echo "$FILES" | while IFS=: read -r out apk entry hash; do
  unzip -p "$apk" "$entry" > "$DEST.new/$out" 2>/dev/null || fail "$(basename "$apk") no contiene $entry"
  [ "$(sha "$DEST.new/$out")" = "$hash" ] || fail "$out no coincide con el esperado (¿versión equivocada de $(basename "$apk")?)"
  echo "OK  $out"
done

rm -rf "$DEST"; mv "$DEST.new" "$DEST"
echo "Listo: archivos de Qualcomm en $DEST"
echo "No los subas a un repositorio público: son propietarios (ya están en .gitignore)."
