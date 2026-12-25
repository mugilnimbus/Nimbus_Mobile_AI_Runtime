#!/usr/bin/env bash
# Builds libnimbus_npu.so and libnimbus-htp-v79.so into ai-runtime/native/out.
# Needs git and Docker. The first run downloads llama.cpp and Qualcomm's toolchain image (about 2.5 GB).
set -euo pipefail
COMMIT=0e0a8c2e4f414ba22a5ce609c2d89dd62c0e7976
IMAGE=ghcr.io/snapdragon-toolchain/arm64-android:v0.8@sha256:e39e5e9c0957550a92c0de756b7556d81196c7c7f7328ed80de252bfb4878adf
here=$(cd "$(dirname "$0")" && pwd)
work=${NIMBUS_NATIVE_WORK:-$here/../../var/native}
mkdir -p "$work" "$here/out/arm64-v8a"
work=$(cd "$work" && pwd)
stamp=$(cat "$here"/patches/*.patch | sha256sum | cut -c1-16)-$COMMIT
if [ "$(cat "$work/llama.stamp" 2>/dev/null)" != "$stamp" ]; then
  rm -rf "$work/llama.cpp"
  git clone -q --filter=blob:none --no-checkout https://github.com/ggml-org/llama.cpp "$work/llama.cpp"
  git -C "$work/llama.cpp" checkout -q "$COMMIT"
  for p in "$here"/patches/*.patch; do git -C "$work/llama.cpp" apply "$p"; done
  echo "$stamp" > "$work/llama.stamp"
fi
flags="-march=armv8.7a+fp16+dotprod+i8mm -fvectorize -ffp-model=fast -fno-finite-math-only -flto -D_GNU_SOURCE -ffunction-sections -fdata-sections"
docker run --rm --network none -u "$(id -u):$(id -g)" -v "$work:/work" -v "$here:/src:ro" --platform linux/amd64 "$IMAGE" bash -c "
  set -e
  cmake -G Ninja -S /src -B /work/build -DLLAMA_DIR=/work/llama.cpp -DCMAKE_BUILD_TYPE=Release \
    -DCMAKE_TOOLCHAIN_FILE=\$ANDROID_NDK_ROOT/build/cmake/android.toolchain.cmake -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-31 \
    -DCMAKE_C_FLAGS='$flags' -DCMAKE_CXX_FLAGS='$flags' -DCMAKE_C_FLAGS_RELEASE='-O3 -DNDEBUG' -DCMAKE_CXX_FLAGS_RELEASE='-O3 -DNDEBUG' \
    -DHEXAGON_SDK_ROOT=\$HEXAGON_SDK_ROOT -DHEXAGON_TOOLS_ROOT=\$HEXAGON_TOOLS_ROOT -DPREBUILT_LIB_DIR=android_aarch64 \
    -DBUILD_SHARED_LIBS=OFF -DGGML_HEXAGON=ON -DGGML_OPENCL=OFF -DGGML_OPENMP=OFF -DGGML_LLAMAFILE=OFF -DGGML_NATIVE=OFF -DLLAMA_OPENSSL=OFF \
    -DLLAMA_BUILD_COMMON=ON -DLLAMA_BUILD_TOOLS=OFF -DLLAMA_BUILD_EXAMPLES=OFF -DLLAMA_BUILD_TESTS=OFF -DLLAMA_BUILD_SERVER=OFF > /work/configure.log 2>&1 || { tail -20 /work/configure.log; exit 1; }
  cmake --build /work/build --target nimbus_npu htp-v79 > /work/build.log 2>&1 || { grep -E 'error|FAILED' /work/build.log | head -20; exit 1; }
  \$ANDROID_NDK_ROOT/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip -o /work/libnimbus_npu.so /work/build/libnimbus_npu.so
"
cp "$work/libnimbus_npu.so" "$here/out/arm64-v8a/"
cp "$(find "$work/build" -name libggml-htp-v79.so | head -1)" "$here/out/arm64-v8a/libnimbus-htp-v79.so"
ls -l "$here/out/arm64-v8a"
