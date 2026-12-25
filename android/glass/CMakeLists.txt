# libkavglass.so, the glass over Kav's maps (glass.cpp), built by build.sh.
cmake_minimum_required(VERSION 3.18)
project(kavglass CXX)
set(CMAKE_CXX_STANDARD 17)
# No folder names in the debug info the build ID is hashed from: the same source and NDK give the same library anywhere.
add_compile_options(-ffile-prefix-map=${CMAKE_SOURCE_DIR}=glass -ffile-prefix-map=${CMAKE_BINARY_DIR}=build
    -ffile-prefix-map=${ANDROID_NDK}=ndk)
add_library(kavglass SHARED glass.cpp)
target_include_directories(kavglass PRIVATE include)
target_link_libraries(kavglass PRIVATE GLESv3)
# Only the JNI functions are exported; pages of 16 KB, as Android 15 and later phones may use.
target_compile_options(kavglass PRIVATE -fvisibility=hidden -Os -fno-exceptions -fno-rtti -ffunction-sections -fdata-sections)
target_link_options(kavglass PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL -Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384)
