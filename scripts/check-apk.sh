#!/usr/bin/env bash
# Checks a built release APK before it is published: scripts/check-apk.sh <file.apk>
# A missing engine library or an NPU library does not fail a build, so this looks inside the APK.
set -euo pipefail
apk="$1"
max_mb=45
files=$(unzip -Z1 "$apk")
failed=0
fail() { echo "FAIL  $1"; failed=1; }

grep -q "^lib/arm64-v8a/liblitertlm_jni\.so$" <<<"$files" || fail "liblitertlm_jni.so is missing: no model would run"
unused=$(grep -i -E '/lib[^/]*(qnn|geniex|hexagon|htp|npu|cdsprpc|PlatformValidator|hta_)[^/]*\.so$' <<<"$files" || true)
other=$(grep -E '^lib/' <<<"$files" | grep -v '^lib/arm64-v8a/' || true)
[ -z "$other" ] || fail "libraries for other processors are back"
[ -z "$unused" ] || fail "NPU libraries are back: $(tr '\n' ' ' <<<"$unused")"

mb=$(( $(stat -c %s "$apk") / 1000000 ))
[ "$mb" -le "$max_mb" ] || fail "the APK is $mb MB, over the limit of $max_mb MB"

sdk="${ANDROID_HOME:-$HOME/Android/Sdk}"
badging=$("$(ls -d "$sdk"/build-tools/* | sort -V | tail -1)/aapt2" dump badging "$apk")
grep -q "^package: name='com.nimbus.ai.runtime' " <<<"$badging" || fail "the package name is not com.nimbus.ai.runtime: updates would not install"
! grep -q "^application-debuggable" <<<"$badging" || fail "the APK is a debug build"

[ "$failed" = 0 ] && echo "pass  $(basename "$apk"): $mb MB, the engine library is inside and no NPU library is"
exit "$failed"
