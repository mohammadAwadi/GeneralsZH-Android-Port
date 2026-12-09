#!/bin/bash
# GeneralsX @build Android port 08/12/2026 Local (WSL / Linux) build of both engines and the APK,
# using the developer's own NDK and vcpkg. build-dual-hz.sh goes through build-local-sandboxed.sh,
# which is meant for the cloud sandbox: it needs sudo, installs a second SDK/vcpkg under /opt and
# would reconfigure build/android-vulkan with a different toolchain (a full rebuild).
#
# Same result as build-dual-hz.sh: libmain.so/libgenerals.so (30 Hz) + libmain60.so/libgenerals60.so
# (60 Hz), stripped (except DXVK), packaged by package-android-zh.sh.
#
# GeneralsX @build Android port 08/12/2026 One build directory per engine: build/android-vulkan
# (30 Hz) and build/android-vulkan-60 (60 Hz). SAGE_HIGH_FPS_SIM is a compile definition of every
# translation unit, so flipping it inside one directory made Ninja rebuild the whole engine on
# every pass. With a directory each, a directory's configuration never changes and an edit to
# one .cpp recompiles that file once per engine, then relinks. The 60 Hz directory needs one full
# build the first time it is created.
#
# Usage:  bash scripts/build/android/build-dual-local-wsl.sh [--skip-60]
#   --skip-60  build only the 30 Hz engines and reuse build/libmain60.so + build/libgenerals60.so
#              from an earlier run (faster, but the 60 Hz engines keep their old code).
# Overrides: ANDROID_NDK_HOME, VCPKG_ROOT, ANDROID_HOME (defaults below).
set -euo pipefail

SKIP_60=0
for arg in "$@"; do
    case "$arg" in
        --skip-60) SKIP_60=1 ;;
        *) echo "ERROR: unknown argument '$arg' (usage: $0 [--skip-60])"; exit 1 ;;
    esac
done

REPO="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
cd "$REPO"
PRESET=android-vulkan
BUILD="build/${PRESET}"         # 30 Hz engines (also DXVK, SDL, hooks: what gets packaged)
BUILD60="build/${PRESET}-60"    # 60 Hz engines only

export ANDROID_NDK_HOME="${ANDROID_NDK_HOME:-$HOME/Android/Sdk/ndk/27.2.12479018}"
export VCPKG_ROOT="${VCPKG_ROOT:-$HOME/vcpkg}"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"
export ANDROID_SDK_ROOT="$ANDROID_HOME"

# --- checks --------------------------------------------------------------------
fail=0
[ -f "$ANDROID_NDK_HOME/build/cmake/android.toolchain.cmake" ] || { echo "ERROR: no NDK at ANDROID_NDK_HOME=$ANDROID_NDK_HOME"; fail=1; }
[ -f "$VCPKG_ROOT/scripts/buildsystems/vcpkg.cmake" ] || { echo "ERROR: no vcpkg at VCPKG_ROOT=$VCPKG_ROOT"; fail=1; }
[ -d "$ANDROID_HOME/platforms" ] || { echo "ERROR: no Android SDK platforms at ANDROID_HOME=$ANDROID_HOME"; fail=1; }
for tool in cmake ninja; do
    command -v "$tool" >/dev/null 2>&1 || { echo "ERROR: '$tool' not on PATH"; fail=1; }
done
if [ ! -x android/gradlew ] && ! command -v gradle >/dev/null 2>&1; then
    echo "ERROR: no 'gradle' on PATH and no android/gradlew (needed to package the APK)."
    fail=1
fi
if [ "$SKIP_60" = 1 ]; then
    for f in build/libmain60.so build/libgenerals60.so; do
        [ -f "$f" ] || { echo "ERROR: --skip-60 needs $f from an earlier run"; fail=1; }
    done
fi
[ $fail -eq 0 ] || exit 1

STRIP="$(ls "$ANDROID_NDK_HOME"/toolchains/llvm/prebuilt/*/bin/llvm-strip | head -1)"

# ccache makes switching between the 30 Hz and 60 Hz passes cheap after the first run.
LAUNCHER_ARGS=""
if command -v ccache >/dev/null 2>&1; then
    export CCACHE_DIR="${CCACHE_DIR:-$HOME/.cache/ccache}"
    ccache --set-config=max_size=8G >/dev/null
    ccache --set-config=compiler_check=content >/dev/null
    LAUNCHER_ARGS="-DCMAKE_C_COMPILER_LAUNCHER=ccache -DCMAKE_CXX_COMPILER_LAUNCHER=ccache"
    echo "==> ccache enabled ($CCACHE_DIR)"
fi

# configure <build dir> <ON|OFF>: only when the directory is new or not set up as asked, so a
# directory that is already right is never touched (touching it is what forces rebuilds).
configure() {
    local dir="$1" hz="$2" want_launcher="" have
    have="$(grep -s '^SAGE_HIGH_FPS_SIM:BOOL=' "$dir/CMakeCache.txt" | cut -d= -f2 || true)"
    if [ -n "$LAUNCHER_ARGS" ] && ! grep -qs '^CMAKE_CXX_COMPILER_LAUNCHER:STRING=ccache' "$dir/CMakeCache.txt"; then
        want_launcher=1
    fi
    if [ "$have" = "$hz" ] && [ -z "$want_launcher" ]; then
        echo "==> $dir already configured (SAGE_HIGH_FPS_SIM=$hz)"
        return
    fi
    echo "==> Configure $dir ($PRESET, SAGE_HIGH_FPS_SIM=$hz)"
    # shellcheck disable=SC2086
    cmake --preset "$PRESET" -B "$dir" -DSAGE_HIGH_FPS_SIM="$hz" $LAUNCHER_ARGS >/dev/null
}

ZH_LIB="$BUILD/GeneralsMD/Code/Main/libmain.so"
BASE_LIB="$BUILD/Generals/Code/Main/libgenerals.so"
ZH_LIB60="$BUILD60/GeneralsMD/Code/Main/libmain.so"
BASE_LIB60="$BUILD60/Generals/Code/Main/libgenerals.so"

# --- pass 1: 60 Hz ---------------------------------------------------------------
if [ "$SKIP_60" = 0 ]; then
    echo "=== pass 1 of 2: 60 Hz engines ($BUILD60) ==="
    [ -f "$BUILD60/CMakeCache.txt" ] || echo "    (new directory: the first build here compiles everything once)"
    configure "$BUILD60" ON
    cmake --build "$BUILD60" --target z_generals g_generals
    mkdir -p build
    # Stripped copies: the directory's own libraries stay untouched, so Ninja keeps them up to date.
    "$STRIP" --strip-unneeded -o build/libmain60.so "$ZH_LIB60"
    "$STRIP" --strip-unneeded -o build/libgenerals60.so "$BASE_LIB60"
    echo "60 Hz engines set aside: build/libmain60.so, build/libgenerals60.so"
else
    echo "=== pass 1 skipped (--skip-60): reusing build/libmain60.so + build/libgenerals60.so ==="
fi

# --- pass 2: 30 Hz + everything else ---------------------------------------------
echo "=== pass 2 of 2: 30 Hz engines + DXVK + hooks ($BUILD) ==="
configure "$BUILD" OFF
touch GeneralsMD/Code/Main/AndroidCrashHandler.cpp   # fresh "[build compiled ...]" stamp
cmake --build "$BUILD" --target z_generals g_generals dxvk_d3d8_install \
    main_hook file_redirect_hook gsl_alloc_hook hook_impl

# --- strip (never the DXVK libraries: stripping them crashes on real hardware) ---
for lib in "$ZH_LIB" "$BASE_LIB" \
           "$BUILD/_deps/sdl3-build/libSDL3.so" \
           "$BUILD/_deps/sdl3_image-build/libSDL3_image.so" \
           "$BUILD/_deps/openal_soft-build/libopenal.so" \
           "$BUILD/libgamespy.so" \
           "$BUILD/_deps/adrenotools-build/libadrenotools.so" \
           "$BUILD/_deps/adrenotools-build/src/hook/libgsl_alloc_hook.so" \
           "$BUILD/_deps/adrenotools-build/src/hook/libhook_impl.so" \
           "$BUILD/_deps/adrenotools-build/src/hook/libmain_hook.so" \
           "$BUILD/_deps/adrenotools-build/src/hook/libfile_redirect_hook.so"; do
    [ -f "$lib" ] && "$STRIP" --strip-unneeded "$lib"
done

# --- staging: reuse the fonts / default driver already in the Android assets -----
export GX_ANDROID_STAGING="${GX_ANDROID_STAGING:-$REPO/android-staging}"
mkdir -p "$GX_ANDROID_STAGING"
if [ ! -f "$GX_ANDROID_STAGING/fonts/arial.ttf" ] && [ -f android/app/src/main/assets/gamedata/fonts/arial.ttf ]; then
    mkdir -p "$GX_ANDROID_STAGING/fonts"
    cp android/app/src/main/assets/gamedata/fonts/*.ttf "$GX_ANDROID_STAGING/fonts/"
fi
if [ ! -f "$GX_ANDROID_STAGING/default_driver/meta.json" ] && [ -f android/app/src/main/assets/default_driver/meta.json ]; then
    mkdir -p "$GX_ANDROID_STAGING/default_driver"
    cp -R android/app/src/main/assets/default_driver/. "$GX_ANDROID_STAGING/default_driver/"
fi

# --- package (clean Gradle dir: AGP's incremental packager keeps dead bytes) -------
rm -rf android/app/build
GX_SECOND_GAME_LIB="$REPO/build/libmain60.so" GX_SECOND_BASE_GAME_LIB="$REPO/build/libgenerals60.so" \
    ./scripts/build/android/package-android-zh.sh

APK="android/app/build/outputs/apk/debug/app-debug.apk"
[ -f "$APK" ] || { echo "ERROR: APK not produced"; exit 1; }
cp "$APK" "$REPO/GeneralsXZH-android-local.apk"
echo "=== BUILD SUCCEEDED: $REPO/GeneralsXZH-android-local.apk ($(du -h "$APK" | cut -f1)) ==="
