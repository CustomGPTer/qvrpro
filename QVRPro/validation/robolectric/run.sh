#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-only
# QVR Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
# Forks must keep the torusapps.com credit. See NOTICE.
set -euo pipefail
cd "$(dirname "$0")/../.."
: "${ANDROID_HOME:?Set ANDROID_HOME}"
: "${WIDGET_TEST_CP:?Set the JUnit and Robolectric classpath as described in README.md}"
: "${ROBOLECTRIC_SDK_DIR:?Set ROBOLECTRIC_SDK_DIR to the local Android 15 instrumented jar directory}"
d="$PWD/build-sdk"
out="$PWD/build-tests/widget"
apk="${WIDGET_TEST_APK:-$d/QVRPro.apk}"
if [[ ! -f "$apk" ]]; then echo "A compiled APK is required" >&2; exit 2; fi
mkdir -p "$out/com/android/tools" "$out/frames"
cat > "$out/com/android/tools/test_config.properties" <<PROPS
android_merged_manifest=$d/AndroidManifest.xml
android_resource_apk=$apk
android_custom_package=uk.jj.qvrpro
android_merged_resources=$PWD/app/src/main/res
android_merged_assets=$PWD/assets
PROPS
javac -proc:none -encoding UTF-8 -d "$out" \
  -cp "$d/classes.jar:$WIDGET_TEST_CP:$ANDROID_HOME/platforms/android-37.2/android.jar" \
  validation/robolectric/WidgetTest.java validation/robolectric/AboutTest.java
java -Djava.awt.headless=true -Dcapture="$out/frames" -Drobolectric.offline=true \
  -Drobolectric.dependency.dir="$ROBOLECTRIC_SDK_DIR" \
  -cp "$out:$d/classes.jar:$WIDGET_TEST_CP:$ROBOLECTRIC_SDK_DIR/android-all-instrumented-15-robolectric-12650502-i7.jar" \
  org.junit.runner.JUnitCore uk.jj.qvrpro.WidgetTest uk.jj.qvrpro.AboutTest
