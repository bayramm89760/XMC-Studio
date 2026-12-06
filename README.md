# XMC Studio

XMC Studio is a digital audio workstation for Android, with a native C++ audio
engine and a Kotlin user interface.

## Features

- Multitrack timeline, mixer, and piano-roll MIDI editor
- Built-in instruments, sample playback, SoundFont (SF2), and SFZ playback
- Built-in audio effects and Android Audio Plugin (AAP) hosting
- Project save/load and audio export

## Build

Build with Android Studio or with the Gradle wrapper. The project uses Android
SDK 37, NDK `29.0.14206865`, and CMake 3.22.1.

```shell
./gradlew assembleDebug
./gradlew testDebugUnitTest
```

On Windows, use `gradlew.bat` instead of `./gradlew`.

## License

The original XMC Studio source code is licensed under
[GNU GPL v3.0 or later](LICENSE). Third-party components retain their
respective licenses; see the license files included with those components.
