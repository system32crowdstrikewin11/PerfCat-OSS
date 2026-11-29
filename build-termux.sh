#!/data/data/com.termux/files/usr/bin/bash
set -euo pipefail

export ANDROID_HOME="${ANDROID_HOME:-$HOME/android-sdk}"
export ANDROID_SDK_ROOT="$ANDROID_HOME"

PREFIX="${PREFIX:-/data/data/com.termux/files/usr}"

# Gradle/AGP must run on a JDK 17+ runtime (AGP 8.x requirement)...
if [ -z "${JAVA_HOME:-}" ]; then
  for jdk in "$PREFIX/lib/jvm/java-21-openjdk" "$PREFIX/lib/jvm/java-17-openjdk"; do
    if [ -x "$jdk/bin/java" ]; then
      export JAVA_HOME="$jdk"
      break
    fi
  done
fi

# ...while the app itself is compiled with a real JDK 11 toolchain.
if [ -z "${JDK11:-}" ] && [ -x "$PREFIX/lib/jvm/java-11-openjdk/bin/javac" ]; then
  export JDK11="$PREFIX/lib/jvm/java-11-openjdk"
fi

if [ -x "$PREFIX/bin/aapt2" ]; then
  AAPT2_BIN="$PREFIX/bin/aapt2"
elif command -v aapt2 >/dev/null 2>&1; then
  AAPT2_BIN="$(command -v aapt2)"
else
  echo "ERROR: ARM64 aapt2 not found. Install with: pkg install aapt2" >&2
  exit 1
fi

SDK_PLATFORM="$(ls -1 "$ANDROID_HOME/platforms" 2>/dev/null | sed -nE 's/^android-([0-9]+)$/\1/p' | sort -n | tail -1)"
BUILD_TOOLS="$(ls -1 "$ANDROID_HOME/build-tools" 2>/dev/null | sort -V | tail -1)"
COMPILE_SDK="${SDK_PLATFORM:-35}"
BUILD_TOOLS="${BUILD_TOOLS:-35.0.0}"

# Build ultra-lightweight native C root daemon (libperfcat_native.so) if clang is installed
NATIVE_SRC="app/src/main/c/perfcat_native.c"
NATIVE_OUT="app/src/main/jniLibs/arm64-v8a/libperfcat_native.so"
if [ -f "$NATIVE_SRC" ] && command -v clang >/dev/null 2>&1; then
  mkdir -p "$(dirname "$NATIVE_OUT")"
  echo "Compiling native C root engine -> $NATIVE_OUT ..."
  if ! clang -O2 -s -fPIE -pie -Wl,-z,max-page-size=16384 "$NATIVE_SRC" -o "$NATIVE_OUT" 2>/dev/null; then
    clang -O2 -s -fPIE -pie "$NATIVE_SRC" -o "$NATIVE_OUT"
  fi
  chmod 0755 "$NATIVE_OUT"
  echo "Native C engine ready: $(wc -c < "$NATIVE_OUT") bytes"
else
  echo "Note: clang not found; building without native C engine (shell fallback active)."
fi

echo "=== PerfCat v6.2.2 (MIUIX + C Native Engine) — Termux ARM64 Gradle Builder ==="
echo "ANDROID_HOME : $ANDROID_HOME"
echo "Gradle JDK   : ${JAVA_HOME:-system default}"
echo "JDK11 chain  : ${JDK11:-not found (fallback to Gradle JVM)}"
echo "AAPT2        : $AAPT2_BIN"
echo "COMPILE_SDK  : $COMPILE_SDK"
echo "BUILD_TOOLS  : $BUILD_TOOLS"

TASK="${1:-assembleDebug}"
exec ./gradlew "$TASK" \
  -Pandroid.aapt2FromMavenOverride="$AAPT2_BIN" \
  -PcompileSdkVersion="$COMPILE_SDK" \
  -PbuildToolsVersion="$BUILD_TOOLS" \
  --no-daemon
