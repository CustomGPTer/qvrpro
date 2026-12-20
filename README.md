<p align="center"><img src="screens/qvrpro-icon.svg" width="96" height="96" alt="QVR Pro icon"></p>

<h1 align="center">QVR Pro</h1>

<p align="center"><b>A quick video recorder with a password lock and encrypted recordings.</b><br>A free Android app. No adverts, no tracking, no internet access.</p>

<p align="center"><a href="https://torusapps.com/qvrpro/"><b>Download QVR Pro APK</b></a> &nbsp;·&nbsp; <a href="https://torusapps.com/apps/">All Torus apps</a> &nbsp;·&nbsp; <a href="https://torusapps.com/qvrpro/privacy/">Privacy policy</a></p>

## Security and privacy at a glance

- **No internet permission at all.** QVR Pro cannot send anything anywhere. There is no server, no account and no cloud.
- **Encrypted recordings.** With the lock on, finished recordings are encrypted with AES-256 and kept in the app's private storage, not in your Gallery.
- **Password lock.** 8 characters or more, with optional fingerprint or face unlock, auto-lock and Lock now. Each wrong password makes you wait longer before the next try.
- **Records while locked.** Home-screen icons and widgets still start and stop recording, but nobody can watch, open settings or delete without the password.
- **Nothing leaks out.** Screens with recordings are hidden from screenshots, screen recording and the recent-apps preview. Backup tools can't copy the app's data off the phone.
- **Checked, not claimed.** No adverts, no trackers, no analytics, no location. The [X-ray on torusapps.com](https://torusapps.com/qvrpro/) lists every permission and gives QVR Pro a privacy score of 82.

## Open source

QVR Pro is free and open source under the [GNU GPL version 3](LICENSE), with the additional terms in [NOTICE](NOTICE). Anyone can read the code, check what it does and build it themselves.

- **Source code:** the [`QVRPro/`](QVRPro/) folder.
- **How it is secured:** [SECURITY.md](SECURITY.md) explains the encryption and what it protects against.
- **Every release is checked:** the [Verify release](../../actions/workflows/verify.yml) workflow builds QVR Pro from this code and confirms the published APK matches it file for file (apart from its signature).
- **Forks are welcome,** but they must keep the credit "Based on QVR Pro by Jonathan Jackson – torusapps.com" in their About screen, use their own name and icon, and stay under GPL-3.0.
- **Questions and ideas:** [Torus Apps community](https://github.com/CustomGPTer/torus-community/discussions).

### Build it yourself

Linux or WSL, Python 3, JDK 21, Android SDK Platform 37.2 and Build Tools 37.0.0:

```
cd QVRPro
export ANDROID_HOME=/path/to/android-sdk
python3 scripts/build_sdk.py
python3 ../.github/verify_apk.py QVRPro.apk build-sdk/aligned.apk
```

The last line compares your build with an APK downloaded from torusapps.com or the Releases page.

## About QVR Pro

QVR Pro is the private version of QVR. Tap a recording icon on your home screen to start, and tap it again to stop and save. Finished recordings are encrypted inside the app, and a password lock keeps them to yourself. It installs as a separate app beside QVR and QVRLite, with its own settings and recordings.

### Recording

- **One-tap icons and widgets:** start and stop from the home screen, even while the app is locked.
- **Camera and lens:** back, front or a chosen lens for each icon.
- **Pause and resume:** from the main screen or the notification.
- **Repeat recording:** long recordings split into 300 MB files, with no limit on how many.

### Lock and encryption

- **Password lock:** 8 characters or more, with optional fingerprint or face unlock.
- **Auto-lock:** straight away, or after 30 seconds, 1 minute or 5 minutes, plus Lock now.
- **Encrypted recordings:** finished recordings are encrypted with AES-256 and kept inside the app.
- **No screenshots:** Recordings, Recovery and Playback can't be screenshotted.

### Your recordings

- **Recovery:** recordings cut short are kept so you can check, save or delete them.
- **Private shares:** a share ends after ten minutes, and you can stop it sooner.
- **Exports:** make ordinary video files only when you choose.
- **Folder access:** see and remove the folders QVR Pro can use.

## A Kimcy929 Quick Video Recorder alternative

Looking for **Quick Video Recorder by Kimcy929**? QVR Pro is a free **quick video recorder** and **background video recorder** for Android that does the same job: one-tap recording icons, recording with the screen off (a screen-off, hidden video recorder that starts without opening the app) and repeat recording. Kimcy929's app was last updated in 2021 and its Exodus Privacy report lists an advert kit and two trackers. QVR Pro has none, has no internet access, and adds a password lock and encrypted recordings.

QVR Pro is an independent app. It is not made by, or connected with, Kimcy929.

> **Please read before you download:** Some uses of QVR Pro can break the law. [What the law says](https://torusapps.com/law/#qvrpro).

## Download the QVR Pro APK

- **Official download:** [torusapps.com/qvrpro](https://torusapps.com/qvrpro/), where you confirm you have read the note above before the APK downloads.
- **Needs:** Android 10 or later. **Works on:** phones, tablets, foldables.
- **Installs beside QVR and QVRLite:** it is a separate app, so you can keep all three.
- **Updates:** the free [Torus Apps](https://torusapps.com/torusapps/) app installs every Torus app and keeps them up to date.

## Privacy

| Adverts | Trackers | Internet access |
| :---: | :---: | :---: |
| None | None | No |

Full details: [privacy policy](https://torusapps.com/qvrpro/privacy/) and [terms of use](https://torusapps.com/qvrpro/terms/).

---

QVR Pro is developed by Jonathan Jackson, is open source under GPL-3.0, and is one of the free Android apps at [Torus Apps](https://torusapps.com/), all with no adverts and no tracking. Questions: [hello@torusapps.com](mailto:hello@torusapps.com).

If it's useful to you, you can [buy me a coffee](https://torusapps.com/coffee?from=github). Even one helps, and nothing is ever locked.
