# clock-apps

Tools for making a copy of an Android app that **installs alongside the original**
(different package name) and is **declared as a handler for the standard clock/alarm
intents**, so Android lists it for alarm and timer requests.

`clone_apk.py` does the whole job: decompile, rename, patch, rebuild, sign, check.

## Requirements

- Python 3, Java (JDK)
- [apktool](https://apktool.org/) (jar or installed command)
- Android SDK build-tools (`aapt`, `zipalign`, `apksigner`); `ANDROID_HOME` must point at the SDK

## Usage

```bash
export ANDROID_HOME=/path/to/android-sdk

python3 clone_apk.py SamsungMusic.apk \
    --package com.sec.android.app.musicclock \
    --label "Music Clock" \
    --apktool "java -jar apktool.jar" \
    --out SamsungMusic-clock.apk
```

| Option | Meaning |
|---|---|
| `--package` | New package name (required). Must differ from the original. |
| `--label` | New app label, so you can tell the copy from the original. |
| `--no-clock` | Only clone under a new package; skip the clock/alarm intent filters. |
| `--apktool` | apktool command, e.g. `"java -jar apktool.jar"` (or set `$APKTOOL`). |
| `--sdk` | Android SDK directory (or set `$ANDROID_HOME`). |
| `--keystore` | Sign with your own key (default: a throwaway debug key). |
| `--keep` | Keep the temporary working directory for inspection. |

Install the result with `adb install` or by opening the APK on the phone.

## What it changes

1. **Package name** in the manifest.
2. **Content provider authorities.** Android refuses to install an app whose
   authority is already taken, so every authority is renamed.
3. **Permissions the app defines.** Same reason: two apps cannot define the same permission.
4. **Strings in the code and resources** that name the old package or any of the renamed
   authorities/permissions (`"com.old.pkg"`, `content://com.old.pkg/...`, `"com.old.pkg:process"`),
   so the app keeps talking to its *own* providers and not the original's.
5. **Clock/alarm filters.** An `activity-alias` on the launcher activity declares
   `SET_ALARM`, `SHOW_ALARMS`, `SET_TIMER`, `SHOW_TIMERS`, `DISMISS_ALARM`,
   `SNOOZE_ALARM` and `DISMISS_TIMER`.
6. Rebuilds, zip-aligns, signs, then **checks that no authority or permission overlaps with
   the original** (the script exits with an error if one does).

Class names and the app's own intent action strings are left alone.

## Limits

- **Not a real clock.** The filters only make Android list the app for alarm/timer requests;
  the app gets no alarm features. System shortcuts that are hard-wired to a specific clock package
  (for example Samsung's lock-screen clock) may not pick it. Android has no "clock app" setting.
- **Debug-signed.** The copy has a different signature from the original. It cannot update the
  original, and features that depend on the original's signature (system integration,
  signature permissions) may not work. Android may warn when installing.
- **It starts empty.** The copy has its own data, settings and library, separate from the original.
- **Apps can break.** Sign-in tied to the original package (Google/Firebase/Kakao), hardcoded
  package checks in native code, and `sharedUserId` apps may not work.
  `clone_apk.py` takes one APK, so a split app / app bundle must be merged into a single APK first
  (Clock Maker handles splits itself).
- Both apps answer the same intents, so Android may show a chooser.

## Tested

- Samsung Music 16.2.46.0 (`com.sec.android.app.music`) → `com.sec.android.app.musicclock`:
  builds, installs next to the stock app and plays on a Samsung S24+.

## Legal

You are responsible for having the right to modify and run the APKs you feed in.
This repo contains the tool only; it does not ship any third-party APKs.

## Clock Maker (Android app)

`clock-maker/` is a standalone Android app that does the same thing **on the phone, no computer needed**:

1. Pick any installed app from the list.
2. Choose the new package name (default `<package>.clock`) and app name.
3. It copies the app's APK, renames the package, provider authorities and permissions (manifest,
   resources and dex string constants), adds the clock/alarm intent filters, signs it with a key kept in
   the Android Keystore, and installs it through the system installer.

**Split apps** (base APK plus config/feature splits, which is how most apps from Google Play are
installed) work too. Every APK of the app is cloned with one shared rename map and signed with the same
key, and all of them are installed together in a single install session.

After cloning you choose how to install:

- **Install with adb (no dialog).** The app pairs once with the phone's own *Wireless debugging* (Android 11+),
  then installs by streaming the APKs into a package-installer session over adb, so the system install
  prompt never appears. First use: turn on Developer options > Wireless debugging, tap "Pair device with
  pairing code", and type the code into the Clock Maker notification (or into the app, using split-screen).
  It is paired once; later installs only need Wireless debugging switched on and Wi-Fi connected.
- **Install with the system installer.** The normal install dialog.
- **Save files for adb on a computer.** Writes the APKs to `Download/ClockMaker/<package>/` and shows
  `adb shell "pm install-multiple -r /sdcard/Download/ClockMaker/<package>/*.apk"`.

**Hide from the app drawer.** Tick this when cloning (or pass `--hide` to `clone_apk.py` / the CLI) and the
`LAUNCHER` category is replaced by `INFO`, the standard "front door that is not listed in the app drawer".
The app still handles the clock/alarm requests and still appears in Settings > Apps, from where it can be
opened. (One UI can also hide any app itself: Settings > Home screen > Hide apps on Home and Apps screens.)

Clock Maker is itself declared as a clock/alarm handler.

### Download and updates

The latest build is on the [Releases page](https://github.com/wjairplane/clock-apps/releases) as `ClockMaker.apk`.
Clock Maker checks that page when it starts and shows "Update X available" under the title. Tapping it
downloads the APK, checks the SHA-256 digest GitHub publishes for it, checks that it is the same app signed
with the same key and newer, and then hands it to the installer.

For maintainers:

- The version lives in `clock-maker/gradle.properties` (`clockmaker.version`); the versionCode is derived from it.
  A release must be tagged `v<version>` and carry one `.apk` asset.
- **Updates only install over the same signing key.** Build the release with
  `CLOCKMAKER_KEYSTORE=/path/to/keystore gradle :app:assembleRelease` (optional `CLOCKMAKER_KS_PASS`,
  `CLOCKMAKER_KS_ALIAS`, `CLOCKMAKER_KEY_PASS`; defaults are `android` and `androiddebugkey`). Keep that keystore
  safe and out of git; if it is lost, users have to uninstall and reinstall once.

Layout: `core/` is a plain Kotlin library (binary XML and resources.arsc editors, dex string rewriting
with dexlib2, zip aligner, apksig signing); `app/` is the Android UI. `core` also has a command-line
entry point that was used to test it against a real APK on a computer:

```bash
cd clock-maker
gradle :core:installDist
core/build/install/core/bin/core outDir com.new.package "New Label" keystore.jks storepass base.apk [split.apk ...]
gradle :app:assembleDebug     # needs ANDROID_HOME
```

Limits (in addition to the ones above): dex files with versions
dexlib2 can't read fail with an error; large apps need memory, so the app asks for a large heap; the
installer needs "install unknown apps" enabled for Clock Maker. An app that is only part of a split
set (a lone config split, or a base that requires its splits) is refused with an error.

Not tested on a device: the on-phone adb pairing and install (it uses the libadb-android library), and the
install session. They were compiled and the key/certificate generation was checked on a computer.

Verification done: a real split set (base plus density, language and ABI config splits, made with
bundletool) was cloned; all APKs verify with `apksigner`, share one signing certificate, have the new
package name in the manifest and resource table, and the native library stays 4096-aligned. The app's
own install session (`PackageInstaller`) has not been run on a device. The library's output for Samsung Music 16.2.46.0 was checked with `apksigner`, `aapt`
and a full apktool decode. Its decoded code and resources match the build made with apktool (apart from
default static-field initialisers, which dexlib2 omits and which mean the same thing). It has not been
run on a device yet.
