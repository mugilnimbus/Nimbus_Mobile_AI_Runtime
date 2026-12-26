#!/usr/bin/env bash
# Checks a built release APK before it is published: scripts/check-apk.sh <file.apk>
# A missing engine library or an unused large one does not fail a build, so this looks inside the APK.
set -euo pipefail
apk="$1"
max_mb=80
files=$(unzip -Z1 "$apk")
failed=0
fail() { echo "FAIL  $1"; failed=1; }

for lib in liblitertlm_jni libnimbus_npu libnimbus-htp-v79 libgeniex_core libggml-hexagon; do
  grep -q "^lib/arm64-v8a/${lib}\.so$" <<<"$files" || fail "$lib.so is missing: a chip or model type would stop working"
done
unused=$(grep -E '/(libQnn[^/]*|libgeniex_plugin_qairt|libPlatformValidatorShared|libhta_hexagon[^/]*)\.so$' <<<"$files" || true)
[ -z "$unused" ] || fail "libraries that no engine uses are back: $(tr '\n' ' ' <<<"$unused")"

mb=$(( $(stat -c %s "$apk") / 1000000 ))
[ "$mb" -le "$max_mb" ] || fail "the APK is $mb MB, over the limit of $max_mb MB"

sdk="${ANDROID_HOME:-$HOME/Android/Sdk}"
badging=$("$(ls -d "$sdk"/build-tools/* | sort -V | tail -1)/aapt2" dump badging "$apk")
grep -q "^package: name='com.nimbus.ai.runtime' " <<<"$badging" || fail "the package name is not com.nimbus.ai.runtime: updates would not install"
! grep -q "^application-debuggable" <<<"$badging" || fail "the APK is a debug build"

[ "$failed" = 0 ] && echo "pass  $(basename "$apk"): $mb MB, every engine library is inside"
exit "$failed"
