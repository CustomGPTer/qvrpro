# QVR Pro 1.0.10 · Widget caption fix

22 December 2026 · Rev 9 · uk.jj.qvrpro · version code 11 · Android 10 and later · target API 37

Install over QVR Pro 1.0.9 without uninstalling. The update reads existing names from the same saved presets and requests a refresh of installed widgets. No data conversion is required.

## What changed

RecorderWidget previously used a recording phase as its visible caption whenever a phase was available. It now always shows the preset name. The active control retains its stop badge. A small amber exclamation mark flags failed starts and saves, including when notifications are off. The full localised status remains in the accessibility description. The app-opening widget now announces the correct action.

The fix concerns the caption. Recording can still fail, for example if camera access is denied. The recording service and its error handling have not changed.

## Verification

- The prior signed APK and current APK had the same package name, minimum Android version, target, permissions, components, resources and launcher artwork. The decoded manifest differed only in version name and code. Of 87 compiled Java classes, only RecorderWidget changed.
- Built with the Gradle 9.6.0 wrapper, JDK 21, Android platform 37.2 and Build Tools 37.0.0. APK alignment and archive checks passed.
- The existing host suites passed 1,303 assertions. Product, shortcut, notification, interface and APK checks also passed.
- Additional JVM simulations covered 324 widget observations and 4,002 assertions using simulated Android API levels 29, 30, 31, 33, 35 and 37. The checks included separate and shared presets, custom names, sizing, badge drawing, tap routes and removal.
- Robolectric 4.15.1 tests on Android 15 loaded the compiled app classes and resources from each signed APK. They reproduced the old captions and verified the new ones. Tests included a tap with camera and microphone permissions denied, a stale caption refreshed by a simulated package replacement, pause and resume, saving, retry, Unicode names, widget sizing and all eight languages. See validation/robolectric.
- Recording states were simulated. The software emulator did not complete boot, so installing over the prior version, physical capture and the Galaxy S23 launcher remain unverified.

## Signing

The previous APK was checked with apksigner verify -v --print-certs before signing. Checking with --min-sdk-version 23 also verified the older signing schemes. Both reports match the update. The original key was used with v1, v2 and v3 explicitly enabled and v4 disabled.

Certificate SHA-256
39ab26d0542e4fe9b4854cc4a60cab9d611eb68f1e803ba4a60e3f5131c8bbf7

APK SHA-256
f740e74472ef0cd39487709dcc3a5284eb8fe9003ddf85a31f18f40f247e98ec
