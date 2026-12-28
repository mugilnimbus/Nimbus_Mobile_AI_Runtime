# Builds the engine library into var/npu-engine/jniLibs. Needs the llama.cpp checkout of ../npu-first.
set -e
here=$(cd "$(dirname "$0")" && pwd); work=$(cd "$here/../../../var/npu-engine" && pwd); src=$work/llama.cpp
mkdir -p "$src/examples/npu-engine" "$work/jniLibs/arm64-v8a"
cp "$here/engine_jni.cpp" "$src/examples/npu-engine/"
cat > "$src/examples/npu-engine/CMakeLists.txt" <<'C'
add_library(npu_engine SHARED engine_jni.cpp)
target_link_libraries(npu_engine PRIVATE llama-common llama log ${CMAKE_THREAD_LIBS_INIT})
target_compile_features(npu_engine PRIVATE cxx_std_17)
C
grep -q npu-engine "$src/examples/CMakeLists.txt" || sed -i 's/^\( *\)add_subdirectory(simple)$/\1add_subdirectory(simple)\n\1add_subdirectory(npu-engine)/' "$src/examples/CMakeLists.txt"
bash "$work/lbuild.sh" npu_engine ggml-hexagon htp-v79
grep -E 'error:' "$src/build.log" && exit 1
out=$work/jniLibs/arm64-v8a
find "$src/build-snap" -name libnpu_engine.so -exec cp {} "$out/" \;
for l in llama llama-common ggml ggml-base ggml-cpu ggml-hexagon ggml-opencl; do cp "$src/build-snap/bin/lib$l.so" "$out/"; done
cp "$src/build-snap/ggml/src/ggml-hexagon/libggml-htp-v79.so" "$out/"
ls -la "$out"
