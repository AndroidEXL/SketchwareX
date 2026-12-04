#!/bin/bash
# Generated local Gradle build. Keep project sources and previous outputs intact.
set -o pipefail
GR="/sdcard/.sketchware/mysc/@@SC_ID@@-gradle"
BUILD="$GR/attempts/@@ATTEMPT@@"
TOOLS="${HOME}/.sketchware-build-tools"
ANDROID_HOME="$TOOLS/android-sdk"
export ANDROID_HOME ANDROID_SDK_ROOT="$ANDROID_HOME"
cd "$GR" || { echo "ERROR: cannot open $GR"; exit 1; }

missing=""
for tool in curl unzip java; do
    if ! command -v "$tool" >/dev/null 2>&1; then missing="$missing $tool"; fi
done
if [ -n "$missing" ]; then
    echo "=== Installing missing tools:$missing ==="
    if ! command -v apt-get >/dev/null 2>&1; then
        echo "ERROR: apt-get is unavailable; install curl, unzip and JDK 17 manually." >&2
        exit 1
    fi
    export DEBIAN_FRONTEND=noninteractive
    apt-get update && apt-get install -y curl unzip ca-certificates openjdk-17-jdk-headless || {
        echo "ERROR: dependency installation failed. Check internet, storage and apt output above." >&2
        exit 1
    }
fi
for tool in curl unzip java; do
    command -v "$tool" >/dev/null 2>&1 || { echo "ERROR: $tool is still missing" >&2; exit 1; }
done
java -version || { echo "ERROR: Java setup failed" >&2; exit 1; }
mkdir -p "$TOOLS" "$ANDROID_HOME" || exit 1

# Toolchains live in Ubuntu's home, not /sdcard (which is often mounted noexec).
GRADLE="$TOOLS/gradle-9.3.1/bin/gradle"
if [ ! -f "$GRADLE" ]; then
    echo "=== Downloading Gradle 9.3.1 ==="
    temp=$(mktemp -d "$TOOLS/.gradle-download.XXXXXX") || exit 1
    if ! curl --retry 3 -fL -o "$temp/gradle.zip" https://services.gradle.org/distributions/gradle-9.3.1-bin.zip ||
       ! unzip -oq "$temp/gradle.zip" -d "$temp" ||
       [ ! -f "$temp/gradle-9.3.1/bin/gradle" ]; then
        echo "ERROR: Gradle download or extraction failed; previous files were kept." >&2
        exit 1
    fi
    if [ -e "$TOOLS/gradle-9.3.1" ]; then
        echo "ERROR: Incomplete existing Gradle installation at $TOOLS/gradle-9.3.1; it was kept." >&2
        exit 1
    fi
    mv "$temp/gradle-9.3.1" "$TOOLS/gradle-9.3.1" || exit 1
    rm -rf -- "$temp"
fi

SDKM="$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager"
if [ ! -f "$SDKM" ]; then
    echo "=== Downloading Android command-line tools ==="
    temp=$(mktemp -d "$TOOLS/.sdk-download.XXXXXX") || exit 1
    if ! curl --retry 3 -fL -o "$temp/sdk.zip" https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip ||
       ! unzip -oq "$temp/sdk.zip" -d "$temp" ||
       [ ! -f "$temp/cmdline-tools/bin/sdkmanager" ]; then
        echo "ERROR: Android SDK tools download or extraction failed; previous files were kept." >&2
        exit 1
    fi
    mkdir -p "$ANDROID_HOME/cmdline-tools" || exit 1
    if [ -e "$ANDROID_HOME/cmdline-tools/latest" ]; then
        echo "ERROR: Incomplete existing SDK tools at $ANDROID_HOME/cmdline-tools/latest; they were kept." >&2
        exit 1
    fi
    mv "$temp/cmdline-tools" "$ANDROID_HOME/cmdline-tools/latest" || exit 1
    rm -rf -- "$temp"
fi
# yes may receive SIGPIPE after sdkmanager has accepted all licenses.
(set +o pipefail; yes | bash "$SDKM" --sdk_root="$ANDROID_HOME" --licenses >/dev/null) || {
    echo "ERROR: Android SDK licenses could not be accepted." >&2; exit 1;
}
bash "$SDKM" --sdk_root="$ANDROID_HOME" "platforms;android-37" "build-tools;36.0.0" "platform-tools" || {
    echo "ERROR: Android SDK package installation failed." >&2; exit 1;
}
# BUILD is a fresh generated project; previous projects and output are untouched.
if [ ! -f "$BUILD/app/src/main/AndroidManifest.xml" ] || [ ! -d "$BUILD/app/src/main/java" ]; then
    echo "ERROR: Gradle project has no generated manifest or Java sources. Previous files were kept." >&2
    exit 1
fi
echo "=== Gradle build (assembleDebug) in $BUILD ==="
bash "$GRADLE" -p "$BUILD" assembleDebug --no-daemon
rc=$?
if [ "$rc" -ne 0 ]; then
    echo "=== BUILD FAILED (exit $rc); previous files and APKs were kept ===" >&2
    exit "$rc"
fi
apk_dir="$BUILD/app/build/outputs/apk"
if [ ! -d "$apk_dir" ] || ! find "$apk_dir" -type f -name '*.apk' -print -quit | grep -q .; then
    echo "ERROR: Gradle reported success but no APK was found; previous output was kept." >&2
    exit 1
fi
out="$GR/output/build-$(date +%Y%m%d-%H%M%S)-$$"
mkdir -p "$out" || exit 1
while IFS= read -r -d '' apk; do
    rel=${apk#"$apk_dir"/}
    mkdir -p "$out/$(dirname "$rel")" || exit 1
    cp "$apk" "$out/$rel" || exit 1
done < <(find "$apk_dir" -type f -name '*.apk' -print0)
echo "=== BUILD DONE - APK saved to $out ==="
exit 0
