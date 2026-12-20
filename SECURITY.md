# QVR Pro security

This page explains how QVR Pro protects recordings, in plain terms, with pointers to the code so anyone can check it.

## What QVR Pro protects against

- **Someone picking up your phone.** Recordings, settings and deletion are behind the app's password (and optional fingerprint or face unlock).
- **Someone copying the app's files.** Finished recordings are encrypted. The files on their own are useless without the keys, and the keys never leave the phone in a usable form.
- **Leaks through the system.** Screens that show recordings are hidden from screenshots, screen recording and the recent-apps preview, and Android backup is switched off for the app.
- **Leaks over the network.** QVR Pro has no internet permission, so it cannot send anything anywhere.

It does not protect against a phone that is already compromised (for example rooted with malware running), or against someone who knows your password.

## How recordings are encrypted

1. **Each recording gets its own key.** A fresh random AES-256 key is made for every clip, and the video is stored as seekable AES-256-GCM chunks, so it can be played without decrypting the whole file first (`EncryptedClip.java`).
2. **That key is sealed with a public key.** The clip key is encrypted with an RSA-3072 public key (OAEP padding). Recording only needs the public key, which is why the home-screen icons can record while the app is locked, without being able to play anything back (`VaultKeys.java`, `EncryptedClip.java`).
3. **The private key is sealed to the phone.** The matching private key is encrypted with an AES-256-GCM key held in Android Keystore. That key is created inside the phone's secure hardware where available and cannot be exported (`VaultKeys.java`).
4. **Your password adds a second layer.** With a password set, the private key is also wrapped with a key derived from your password using PBKDF2-HMAC-SHA256 with 600,000 rounds and a random salt (`VaultKeys.java`).
5. **Wrong guesses slow down.** After repeated wrong passwords, the wait before the next try grows step by step up to 3 hours (`VaultKeys.java`).

Keys and passwords are cleared from memory after use where Java allows it.

## Permissions

Camera, microphone, notifications, recording while the screen is off, fingerprint (optional) and Do Not Disturb (optional). No internet, no location, no contacts, no adverts, no trackers and no analytics.

## Check the APK matches this code

Every release is checked automatically: the **Verify release** workflow builds QVR Pro from this source and compares every file inside the published APK with its own build. The only files allowed to differ are the signature files, which only the original signing key can make. You can run the same check yourself with `.github/verify_apk.py`.

## Reporting a problem

If you find a security problem, please email **hello@torusapps.com** with "QVR Pro security" in the subject, rather than opening a public issue. Reports are read by the developer, and confirmed issues are fixed and credited (with your permission) on torusapps.com.
