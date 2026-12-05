<p align="center">
  <img src="src/app/Husk/Assets.xcassets/AppIcon.appiconset/Icon-Default.png" width="120" height="120" alt="HuskPatch">
</p>

<h1 align="center">HuskPatch</h1>

<p align="center">Android apps and games on your iPhone, with a whole Android-style system around them.</p>

<p align="center">
  <a href="https://github.com/Yaryk007/HuskPatch/releases/latest">Download</a>
  ·
  <a href="#whats-new">What's new</a>
  ·
  <a href="#features">Features</a>
  ·
  <a href="#known-limits">Known limits</a>
  ·
  <a href="https://github.com/Leviidev/Husk">Husk (upstream)</a>
</p>

<p align="center">
  <a href="https://github.com/Yaryk007/HuskPatch/releases"><img src="https://img.shields.io/github/v/release/Yaryk007/HuskPatch?style=flat-square&color=1F9E4B&labelColor=111111&label=stable" alt="Latest stable release"></a>
  <a href="https://github.com/Yaryk007/HuskPatch/releases"><img src="https://img.shields.io/github/downloads/Yaryk007/HuskPatch/total?style=flat-square&color=1F9E4B&labelColor=111111" alt="Downloads"></a>
  <a href="LICENSE"><img src="https://img.shields.io/github/license/Yaryk007/HuskPatch?style=flat-square&color=1F9E4B&labelColor=111111" alt="GPL-2.0-or-later"></a>
</p>

> [!NOTE]
> **A note from me.** HuskPatch started as a small fork of Husk to fix Android lagging, freezing and crashing before it
> could draw a single frame. Leviidev liked those fixes and put them into official Husk, so if that was all you needed,
> official Husk has it now. Thank you all for the support that got it there.
>
> Since then HuskPatch has become my own take on Husk, and I'm still working on it. Updates may come at their own pace,
> because I work on other projects too.

HuskPatch is a fork of [Husk](https://github.com/Leviidev/Husk) by Leviidev. It runs the latest Husk code, with ModemOS
as the system, an Android OS mode, and many fixes for apps on the translation layer.

Add an APK, tap it, and it opens full screen. Husk runs it in one of two ways:

- **Translation layer**: the app's own 64-bit Android code runs directly on the iPhone, with Husk standing in for
  Android around it (C library, Java, GL, Vulkan, audio, input). There's no Android boot, so an app starts in seconds.
- **Emulation**: a full LineageOS system under QEMU, for apps the translation layer can't run yet.

## Install

1. Download `HuskPatch-<version>.ipa` from [Releases](https://github.com/Yaryk007/HuskPatch/releases), or the `.tipa` for TrollStore.
2. Sideload it with SideStore, AltStore or TrollStore. HuskPatch needs **iOS 16** or later.
3. Games need [JIT](https://itslevii.dev/docs/jit). Once JIT is on, HuskPatch lets go of the debugger, which is the fix
   that keeps Android from freezing on iOS 26.

### Which release?

| Release | Title | What it is |
|---|---|---|
| **Stable** | `HuskPatch 4.0` | Tested; the in-app update check only offers these. |
| **Beta** | `HuskPatch 4.1 (BETA BUILD)` | Ready for testing before the next stable release. |
| **Dev** | `HuskPatch 4.1 (DEV BUILD)` | Work in progress, to try new things early. Expect bugs. |

Every release lists everything that changed since the previous one, and has the IPA attached.

<a id="whats-new"></a>
## What's new

### 4.1 (in development)

- **Sheets and dialogs stay on screen.** Compose bottom sheets and full-screen dialogs were pushed down past the bottom
  of the screen, which hid their buttons (Keyflow's "create" sheet, for example). Dialog windows are now laid out
  the way Android lays them out.
- **Edge-to-edge apps.** Apps made for Android 15 and later fill the whole screen, under the status bar and the home
  indicator, and are told how much space those take so they keep their buttons clear. **Developer options ›
  Edge-to-edge apps** does this for every app.
- **Smoother sheets, dialogs and toasts.** Each window keeps its own picture, so something animating over an app no
  longer redraws the whole app under it every frame, and frames where nothing changed are skipped.
- **iOS look (test).** In Developer options › App look, choose **Frosted Glass** or **Liquid Glass**. Apps' alerts,
  choice lists and toasts then show as native iOS glass. Tapping one presses the app's real button, so the app behaves
  as it would on Android. Dialogs with text fields or their own layouts keep Android's look.

### 4.0

- **ModemOS is the system.** HuskPatch and ModemOS are merged into one OS, and existing installs move over by themselves.
- **Lock screen**: swipe up to unlock when the system starts.
- **New motion**: background parallax, and apps close back into their icon. A **Bounce** slider in the Lab goes all the
  way down to no bounce.
- **Play Store on the home screen**, with your HuskPatch apps together in an Android folder.
- **Apps side by side** (experimental, Developer options): keep an app with a different engine paused, or running,
  while you open another.

<a id="features"></a>
## Features

### ModemOS

ModemOS is the home screen, lock screen, app drawer, folders, recents and settings, built on Android.

- **Two complete looks**: Material 3 Expressive or Liquid Glass, chosen in setup, in Settings or in the Lab.
- **Colours from your wallpaper.**
- **Android apps get their own icons** and open as ModemOS windows. Running apps stay open in the background, with
  their last picture in Recents.

### Android OS mode

Android OS mode is an optional Android interface instead of ModemOS (Settings › Appearance › Android OS).

- **Android 16 as LineageOS 23.2 has it**: lock screen, home screen with widgets, app drawer, recents with split screen
  and Desktop windows, and three-button or gesture navigation.
- **Notification shade and Quick Settings**, with tiles that work (Internet, Flashlight, Dark theme, JIT, Screen record and
  more), a tile editor, and a brightness slider.
- **Make it yours**: wallpaper colours (tonal spot, vibrant, monochrome), your own photo as wallpaper, icon shapes,
  home-screen layout and folders, and status bar options.
- **System apps**, working through the iPhone where iOS allows: Phone, Messaging, Contacts, Browser, Camera, Clock,
  Calculator, Files, Settings, and a Play Store laid out like Google Play.
- **Screen lock** with swipe, pattern, PIN or password. This is a look, not security: your iPhone's passcode still
  protects your data.
- **Android 13 look** (LineageOS 20) as a developer option.
- **Custom firmware**: boot the emulated Android machine from your own arm64 UEFI disk image (qcow2 or raw).

### Apps on the translation layer

- **Permissions**: Android's permission dialog, followed by the iPhone's own prompt where iOS guards the same thing
  (camera, microphone, location, photos, contacts…). You can change them later in Settings › Apps.
- **Files from the iPhone**: when an app opens a file, the Files or Photos picker appears and the file is copied into the
  app's storage. Files the app saves or shares go to Files, Quick Look or the share sheet.
- **Material You in apps**: apps get Android's dynamic colours, made from your accent colour.
- **Resizable windows**: apps lay out again at a window's new size, and games keep their shape with no black bars.
- **Apps can close themselves** (finishing, `System.exit`) without leaving a black screen or quitting HuskPatch.
- **Android's overscroll** (stretch or glow) instead of iOS's rubber band.
- **Google Play services connection**: apps' Google libraries reach a broker that answers properly (`husk.GmsCore`,
  written from microG's open protocol definitions; none of Google's code is included).
- **Android translation** (experimental): Android's real system services running inside HuskPatch without QEMU, one at
  a time. See [docs/07-android-translation.md](docs/07-android-translation.md).

### Look

- **Material 3 Expressive** controls throughout, using [ExpressiveUI](https://github.com/edenkollcinaku/ExpressiveUI).
- **Icons**: Blue, Green, and Husk's own OG icons (including OG First, the flat icon from 0.2.2), in Settings › Appearance.
- **Developer options** (Settings › Testing › System): hide the system bars, skip the lock screen, animator duration
  scale, disable blur, Show taps, Show refresh rate, App look, Edge-to-edge apps, and the experimental options above.

<a id="known-limits"></a>
## Known limits

- **One Android app per engine at a time.** Opening a second Android app restarts HuskPatch straight into it. The Java
  runtime holds one app per process, so running many Android apps at once would mean rebuilding it.
- **Apps protected by Google Play licensing** (PairIP) show "Something went wrong" and close themselves when they weren't
  installed from Google Play. HuskPatch has no Play Store to vouch for them, and won't bypass that protection.
- **In-app ads**, Google sign-in, Maps, push notifications (FCM) and Play Integrity are not available. Features that need
  them don't work.
- **PS4 games** from upstream Husk are not in these builds: that layer needs Leviidev's unpublished FEXCore fork.
- **Speed**: the translation layer draws app screens on the CPU, so heavy screens can fall below 60 fps.
- New builds are mostly tested by the people using them. If something breaks, open an issue and attach HuskPatch's log.

## Screenshots

<table>
  <tr>
    <td align="center"><img src="Screenshots/gta-san-andreas.jpeg" alt="GTA: San Andreas"><br><sub>GTA: San Andreas</sub></td>
    <td align="center"><img src="Screenshots/minecraft-dungeons.jpeg" alt="Minecraft Dungeons"><br><sub>Minecraft Dungeons</sub></td>
  </tr>
</table>

## Building

**On GitHub** (no Mac needed): open **Actions → Build IPA → Run workflow**, then pick the branch and a channel:

- `dev`, `beta` or `stable` publishes a release with the IPA and a detailed changelog.
- `none` only builds, and keeps the IPA as the run's `Husk-ipa` artifact.

You can override the version and add your own notes above the changelog. Pushes to `main` build without publishing.

**On a Mac** with Xcode, plus `meson`, `ninja`, `pkg-config`, `python3`, `xcodegen`, `qemu-img`, and a Rust toolchain
with `aarch64-apple-ios`:

```sh
./scripts/ci_build.sh
```

That produces `build/Husk.ipa`. Android's Java libraries (`java-runtime`, `android-system`) come from the official Husk
release named in the workflow. Husk's Java framework is built from this repository.

## Credits

- [Leviidev](https://github.com/Leviidev) for Husk itself. HuskPatch is built on it and merges its updates.
- [ExpressiveUI](https://github.com/edenkollcinaku/ExpressiveUI) for the Material 3 Expressive components (MIT).
- [microG](https://github.com/microg) for the open Play services protocol definitions.
- LineageOS, for the system HuskPatch's Android look is copied from.

## Licence

GPL-2.0-or-later. Husk links QEMU (GPLv2), so the shipped app is a combined GPLv2 work and can't go on the App Store.
See [docs/01-licensing.md](docs/01-licensing.md).
