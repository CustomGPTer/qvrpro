# QVR Pro 1.0.11

## Settings and About

The About section credits “Developed by Jonathan Jackson ©” in every language. **More apps** on the main screen and in Settings opens [Torus Apps](https://torusapps.com) in your browser. **Check for updates** opens the [QVR Pro page](https://torusapps.com/qvrpro/). The app does not fetch a catalogue, check versions online or download updates. No internet permission is required.

## Home-screen widgets

The caption keeps your chosen name during start-up, recording, pause, saving and errors. The stop badge still marks the active widget. An amber exclamation mark means a start or save needs attention. Open QVR Pro to check the details. Screen readers announce the name, current status and action. Updating refreshes existing widgets.

## Languages

All on-screen text is in `app/src/main/res/values/strings.xml` (English), with
translations in `values-zh-rCN` (Simplified Chinese), `values-de` (German),
`values-es` (Spanish), `values-fr` (French), `values-pt` (Portuguese, Brazilian
wording), `values-ru` (Russian) and `values-hi` (Hindi). Code reads it through
`Str.t(R.string.name)` or `Str.f(R.string.name, args)`, never as text in the
code. The app follows the phone's language, or the choice in Settings > Theme
settings > Language (Automatic, then each language in its own name); Android 13
and later also list it under the phone's own per-app language setting
(`res/xml/locales_config.xml`). To add a language, copy `values/strings.xml` to
`values-<language>/strings.xml`, translate the text only, keep every name and
every `%1$s` placeholder, then add the language tag and its own-language name to
`Str.LANGUAGES` / `Str.LANGUAGE_NAMES` and the tag to `locales_config.xml`.


QVR Pro is a separate Android app based on QVR Lite 1.0.1-beta1. Its application ID is `uk.jj.qvrpro`, version code is 12, minimum SDK is 29, and target SDK is 37. Each app has its own files and settings.

## Use

1. Open QVR Pro and grant camera and microphone access when requested. Notifications are optional.
2. Create recording shortcuts or widgets in Settings. Tap a shortcut to start its session and tap the same shortcut again to stop and save. The controls remain available during app-password lock. Android manages device-lock restrictions, recording indicators and foreground-service controls.
3. For automatic clip splitting, configure Repeat recording and the time or size limit. Faster repeat transitions is off initially. It overlaps saving with camera restart, which can still leave a gap between clips.
4. Open Recordings for playback, sharing, export and deletion. Open Recovery from the main screen or Recordings. It requires the app password when protection is enabled. Review, retry, export or delete retained originals individually.
5. Turn on app protection under Security settings. Use at least eight characters. Biometric unlock, Lock now and automatic lock are then available. Keep a recoverable copy of the app password and export recordings you need before uninstalling.
6. Use **Stop private shares** under Security to end active private share access early. Each private share normally expires after ten minutes. Recipients can keep copies they already saved.
7. Use **Folder access** in Settings to review and revoke saved folder permissions. QVR Pro releases unused folder permissions and keeps access needed by indexed recordings and recovery items.

## Private capture and storage

Completed private clips are AES-256-GCM encrypted in independently authenticated chunks. A per-clip key is wrapped with the recording public key, so quick capture can save while the app UI and read key are locked. The read key is sealed by Android Keystore and, when enabled, independently wrapped using the app password with PBKDF2-HMAC-SHA256. Strong enrolled biometrics use a separate authentication-bound Keystore key. Wrong passwords trigger escalating delays and preserve recordings.

MediaRecorder requires seekable working files. Active capture and recovery material use app-internal staging before validation and encryption. Interrupted MP4s may have no playable index. In that case recoverable files are retained for review. Android's secure-window protection applies to Recordings, Recovery and Playback even with the app password off. Exports and destinations explicitly set as shared create ordinary media files. A selected cloud-backed provider can sync those files.

An authorised export stops if its app session ends. QVR Pro attempts to remove the new destination after a failed transfer and reports when the provider refuses cleanup. The original stays in QVR Pro. Turning on private output applies to new recordings and unfinished shared saves that can be safely moved to private storage. Completed shared recordings remain at their original destinations.

## Build with the Android SDK

Use Linux or WSL with Python 3, a JDK containing javac, Android SDK Platform 37.2 and Build Tools 37.0.0. The sibling handover describes signing. For an unsigned aligned build:

```sh
export ANDROID_HOME=/absolute/path/to/android-sdk
python3 scripts/build_sdk.py
```

With `QVR_KEYSTORE`, `QVR_PASSWORD_FILE` and `QVR_KEY_ALIAS=qvrpro-release` set, the same command writes and verifies the signed `build-sdk/QVRPro.apk`. `QVR_PASSWORD_FILE` is a private file containing the raw one-line keystore password.

Run `./gradlew assembleRelease` with the same SDK and JDK to build through the Gradle 9.6.0 wrapper. It invokes the SDK build and writes the APK to `build/outputs/apk/release/`. The wrapper downloads its Gradle distribution on first use and verifies the pinned SHA-256. Python is `python3` by default, or set `QVR_PYTHON`. For Android Studio and the native plugin pipeline use `-PandroidStudio` or set `androidStudio=true` in local Gradle properties. That pipeline uses Android Gradle Plugin 9.4.0 and SDK 37.2.

Run `python3 scripts/test_host.py` for host checks. After the SDK build, run the product, shortcut, notification, interface and APK scripts in `scripts/`. The `validation/` project builds an isolated, same-signed instrumentation APK for a test emulator.
