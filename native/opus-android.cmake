# audiopus_sys delegates to cmake-rs, which has no Android ABI option.
set(ANDROID_ABI arm64-v8a)
set(ANDROID_PLATFORM android-26)
include("$ENV{ANDROID_NDK_HOME}/build/cmake/android.toolchain.cmake")
