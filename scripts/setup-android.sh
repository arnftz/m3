#!/usr/bin/env bash
set -euo pipefail

project_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
toolchain_dir="$project_dir/.android-dev"
export ANDROID_HOME="$toolchain_dir/sdk"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
export GRADLE_USER_HOME="$toolchain_dir/gradle-cache"

gradle_version=8.9
gradle="$toolchain_dir/gradle-$gradle_version/bin/gradle"
sdk_tools="$ANDROID_HOME/cmdline-tools/latest"
sdkmanager="$sdk_tools/bin/sdkmanager"
sdk_archive=commandlinetools-linux-15859902_latest.zip

disk_status() {
    df -h -- "$project_dir"
    du -sh -- "$toolchain_dir"
}

download_archive() {
    local url=$1 checksum=$2 archive=$3
    curl --fail --location --silent --show-error --proto '=https' --proto-redir '=https' \
        --connect-timeout 15 --max-time 900 --output "$archive" "$url"
    printf '%s  %s\n' "$checksum" "$archive" | sha256sum --check --status
    unzip -q "$archive" -d "$staging"
    rm -- "$archive"
}

mkdir -p -- "$toolchain_dir" "$ANDROID_HOME/cmdline-tools"
staging=$(mktemp -d "$toolchain_dir/download.XXXXXXXX")
cleanup() {
    local result=$?
    rm -rf -- "$staging"
    disk_status || true
    exit "$result"
}
trap cleanup EXIT
disk_status

if [[ ! -x "$sdkmanager" ]]; then
    printf '\nDownloading Android command-line tools\n'
    download_archive "https://dl.google.com/android/repository/$sdk_archive" \
        4e4c464f145a7512b57d088ac6c278c03c9eea610886b35a5e0804e74eedf583 "$staging/$sdk_archive"
    mv -T -- "$staging/cmdline-tools" "$sdk_tools"
    disk_status
fi

if [[ ! -x "$gradle" ]]; then
    printf '\nDownloading Gradle %s\n' "$gradle_version"
    download_archive "https://services.gradle.org/distributions/gradle-$gradle_version-bin.zip" \
        d725d707bfabd4dfdc958c624003b3c80accc03f7037b5122c4b1d0ef15cecab "$staging/gradle.zip"
    mv -T -- "$staging/gradle-$gradle_version" "$toolchain_dir/gradle-$gradle_version"
    disk_status
fi

if [[ ! -f "$ANDROID_HOME/platforms/android-35/android.jar" ||
      ! -x "$ANDROID_HOME/build-tools/34.0.0/aapt2" ||
      ! -x "$ANDROID_HOME/platform-tools/adb" ]]; then
    printf '\nInstalling Android SDK packages\n'
    "$sdkmanager" --sdk_root="$ANDROID_HOME" 'platforms;android-35' 'build-tools;34.0.0' platform-tools
    disk_status
fi

printf '\nBuilding the debug APK\n'
"$gradle" --project-dir "$project_dir" --no-daemon :app:assembleDebug
apk="$project_dir/app/build/outputs/apk/debug/app-debug.apk"
test -s "$apk"
printf '\nAPK: %s\n' "$apk"
