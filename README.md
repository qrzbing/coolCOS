# CoolCOS

Standalone LSPosed module (`dev.coolcos.xposed`) for ColorOS 16 (Android 16):

- **`com.android.launcher`** (`ColorOsLauncherFix`): eliminates third-party launcher home-return delay and restores the swipe-up floating-window ("小窗") gesture.
- **`com.android.systemui`** (`WpLockScreenHook`): Windows 10 Mobile lock screen with OnePlus red hour-`1` accent, live notifications/media bar, icon pack support (unread badges + camera shortcut), and 1:1 swipe-up curtain unlock while preserving native PIN, UDFPS, Face Unlock, AOD, and frosted Control Center.
- **Settings UI** (`MainActivity`): open **CoolCOS** from the app drawer or LSPosed Manager module settings to pick which installed ADW/Nova icon pack is used on the lock screen and customize the bottom-right lock screen shortcut (Camera, Flashlight, any installed app, or Hidden) — all changes apply immediately without restarting SystemUI.

Toggle either feature independently via LSPosed scope selection. Emergency kill-switch for lock screen only: `touch /data/local/tmp/wp_lock_disable`.

## Preview

<p>
  <img src="docs/lockscreen.jpg" alt="WM10 lock screen with Arcticons icon pack" width="300" />
</p>

## Build

```sh
ANDROID_HOME=/path/to/android-sdk ./build.sh
```

Output: `build/coolcos.apk` (also runs `WpLockLogicTest`).

## Install via ADB (root)

```sh
adb push build/coolcos.apk /data/local/tmp/coolcos.apk
adb shell 'su -c "pm install -r /data/local/tmp/coolcos.apk && rm -f /data/local/tmp/coolcos.apk"'
```

Enable **CoolCOS** in LSPosed Manager for `com.android.launcher` and/or `com.android.systemui`, then restart the scoped process(es).

## Release

GitHub Actions (`.github/workflows/release.yml`) runs only when a `v*` tag is pushed (or on manual dispatch):

1. Update `android:versionCode` and `android:versionName` in `AndroidManifest.xml` and commit.
2. Push a matching tag (e.g. `git tag v0.1.0 && git push origin main v0.1.0`) to automatically run unit tests, build a signed release APK, and publish a GitHub Release.
