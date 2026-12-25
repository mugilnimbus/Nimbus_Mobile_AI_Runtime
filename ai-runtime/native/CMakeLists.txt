cmake_minimum_required(VERSION 3.22)
project(nimbus_npu CXX C)
set(LLAMA_DIR "" CACHE PATH "llama.cpp at the pinned commit, with the patches")
add_subdirectory(${LLAMA_DIR} llama)

add_library(nimbus_npu SHARED engine.cpp)
target_link_libraries(nimbus_npu PRIVATE llama-common llama log)
target_compile_features(nimbus_npu PRIVATE cxx_std_17)
# One library with only the JNI functions visible, so it can live beside another llama.cpp in the same app.
target_link_options(nimbus_npu PRIVATE -Wl,--version-script=${CMAKE_CURRENT_SOURCE_DIR}/exports.map -Wl,--gc-sections -Wl,-Bsymbolic -Wl,-z,max-page-size=16384)
