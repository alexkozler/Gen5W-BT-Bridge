#!/bin/sh
# Installs the Android SDK pieces the phone app is built against into $BRG_ANDROID_SDK
# (default /opt/android-sdk, meant to be the Docker volume bridge-android-sdk). docs/build.md has
# the full steps. Runs in the build image (needs Java 17+ and unzip):
#
#   docker volume create bridge-android-sdk
#   docker run --rm -v bridge-android-sdk:/opt/android-sdk -v "<folder with the zip>:/dl:ro" \
#       -v "<repo>:/src:ro" bridge-build sh /src/tools/android-sdk/install.sh \
#       /dl/commandlinetools-linux-17093898_latest.zip
#
# The command-line tools zip comes from
#   https://dl.google.com/android/repository/commandlinetools-linux-17093898_latest.zip
# and is checked against the size and SHA-1 in Google's index
# (https://dl.google.com/android/repository/repository2-3.xml). The packages are downloaded from
# the same place by Google's Android CLI, which checks them against that index too.
#
# Installing accepts the Android Software Development Kit License Agreement
# (https://developer.android.com/studio/terms): the Android CLI shows the link and records the
# acceptance in licenses/android-sdk-license, without asking. Both packages below are under that
# licence only. The CLI collects usage data (commands and flags) unless given --no-metrics, which
# this script always passes. (Command-line tools 24's sdkmanager is only a wrapper for the CLI and
# has no way to pass that flag, so it is not used here.)
set -e
SDK=${BRG_ANDROID_SDK:-/opt/android-sdk}
ZIP=${1:?usage: install.sh <commandlinetools-linux-17093898_latest.zip>}

CLT_SIZE=172115615
CLT_SHA1=004febf4fc1c08a429c3a8bb9811ce5b48c69652
# What the build uses: the API 37 (Android 17) platform's android.jar, and build-tools 37 for
# apksigner (an independent check of the signatures) and for a later Gradle build.
PACKAGES="platforms/android-37.0 build-tools/37.0.0"

[ "$(wc -c < "$ZIP" | tr -d ' ')" = "$CLT_SIZE" ] || { echo "$ZIP: wrong size" >&2; exit 1; }
[ "$(sha1sum "$ZIP" | cut -d' ' -f1)" = "$CLT_SHA1" ] || { echo "$ZIP: SHA-1 does not match Google's index" >&2; exit 1; }
echo "command-line tools zip: size and SHA-1 ok"

mkdir -p "$SDK"
if [ "$(sed -n 's/^Pkg.Revision=//p' "$SDK/cmdline-tools/latest/source.properties" 2>/dev/null)" != "24.0" ]; then
    T=$(mktemp -d)
    unzip -q "$ZIP" -d "$T"
    mkdir -p "$SDK/cmdline-tools"
    rm -rf "$SDK/cmdline-tools/latest"
    mv "$T/cmdline-tools" "$SDK/cmdline-tools/latest"
    rm -rf "$T"
fi
CLI="$SDK/cmdline-tools/latest/bin/android --no-metrics --sdk=$SDK"

# shellcheck disable=SC2086
$CLI sdk install $PACKAGES
$CLI sdk list
