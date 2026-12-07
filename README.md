# XMC Studio

XMC Studio is an Android digital audio workstation (DAW) for arranging, editing,
and playing music on your device. It combines a Kotlin interface with a native
C++ audio engine and supports built-in instruments, samples, and compatible
Android audio plug-ins.

> **Project status:** This is the first public source release. XMC Studio is
> under active development; compatibility and features may vary by device and
> by plug-in.

## Features

- Multitrack projects with a timeline, mixer, and piano-roll MIDI editor
- Keyboard and guitar performance views
- Built-in instruments, sample playback, and audio effects
- SoundFont (`.sf2`) instruments and SFZ instruments
- Hosting for compatible Android Audio Plugin (AAP) plug-ins
- Project save/load and audio export

### Audio and plug-in technologies

- **Oboe** provides Android audio I/O for the native engine, with a low-latency
  audio path where supported by the device.
- **sfizz** powers SFZ instrument playback, including sample-based instruments.
- **AAP (Android Audio Plugin)** support lets XMC Studio discover and host
  compatible Android audio plug-ins. Plug-in availability and features depend
  on the installed plug-in; some embedded plug-in UIs require Android 11 or
  later.
- The application and native engine are built with **Kotlin, Jetpack Compose,
  C++17, JNI, and CMake**.

## Requirements

- Android 10 (API 29) or later
- Android Studio or a compatible JDK 17 environment
- Android SDK 37
- Android NDK `29.0.14206865`
- CMake `3.22.1`

The app currently builds native libraries for `arm64-v8a` and `x86_64`.

## Build from source

Clone the repository and let Android Studio install the required SDK, NDK, and
CMake versions, or build from a terminal with the included Gradle wrapper.

On Windows:

```powershell
.\gradlew.bat testDebugUnitTest
.\gradlew.bat assembleDebug
.\gradlew.bat assembleRelease
```

On macOS or Linux:

```shell
./gradlew testDebugUnitTest
./gradlew assembleDebug
./gradlew assembleRelease
```

Debug APKs are written to `app/build/outputs/apk/debug/`. The release build is
unsigned unless you configure your own Android release signing credentials;
never commit signing keys or passwords to the repository.

## Releases and distribution

The [GitHub Releases](https://github.com/bayramm89760/XMC-Studio/releases)
page provides source archives and installable APKs for published versions. The
`v1.0` release includes the first release-signed APK. Android updates must be
signed with the same private release key; keep that key backed up and do not
publish it. F-Droid distribution requires a separate metadata contribution and
review, and XMC Studio is not listed on F-Droid at this time.

## Third-party components

This project includes or uses third-party software, including Oboe, sfizz,
Android Audio Plugin components, and LAME. Their copyright and license terms
remain in effect. Refer to the license files distributed with each component
under `app/src/main/cpp/` and its `third_party/` directories.

## Contributing and support

Bug reports and feature requests are welcome in
[GitHub Issues](https://github.com/bayramm89760/XMC-Studio/issues). When
reporting an audio or plug-in issue, include the Android version, device model,
steps to reproduce, and relevant logs when available. Do not attach private
presets or other files unless they are necessary and you have permission to
share them.

## License

Original XMC Studio source code is licensed under
[GNU GPL v3.0 or later](LICENSE). This does not replace the separate licenses
of bundled or linked third-party components.
