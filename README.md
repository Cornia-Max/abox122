# abox122: Undertone

An Android voice changer that rebuilds your speech in another voice instead of shifting its pitch. It works live, on
sound and video files, and in calls opened inside the app. Everything runs on the phone.

<img src="docs/screens/live_on.png" width="200"> <img src="docs/screens/convert_working.png" width="200"> <img src="docs/screens/voices.png" width="200"> <img src="docs/screens/clone.png" width="200">

## What it does

- **Live.** Your voice comes out as another one about 0.3 seconds later on a phone that keeps up. The chart shows both.
- **Convert.** Pick any sound or video file the phone can play. A video comes back as the same video with the new voice.
- **Clone.** Learn a voice from a clip of up to an hour. Undertone finds the cleanest moments and leaves out other people.
- **Blend.** Mix two voices into one that belongs to nobody.
- **Calls.** Open Discord's website, Jitsi Meet or another calling site inside the app; the site hears the new voice.
- **Tune.** Keep your own melody and energy, change pitch, and silence the room between words.

## Limits

- The separate Discord app and ordinary phone calls hear your real voice. Android keeps each app's microphone to itself.
- Loading Discord's website inside another app isn't something Discord officially supports.
- Sound is 16 kHz, like a good phone call rather than a studio recording.
- Converting a file replaces the whole soundtrack, so music and background sound are lost.
- The first clone downloads 387 MB. Clips that sound like a child's voice are refused.

## What has been tested

- On an Android 13 emulator, with the release build: the main screens, live mode, picking a video, converting it and
  getting the same video back. The test suite also reads MP3, M4A, WAV, OGG, FLAC, MP4, WebM, MKV and MOV files there.
- On a desktop, with the app's own code: the voice engine, cloning from a messy ten-minute recording, the cloning
  download, and the call microphone through a real WebRTC connection.
- Not yet: a physical phone, a clone finished on Android (the emulator was too slow to complete one), calls inside
  Android's own web view (the emulator's is broken), or a signed-in Discord call.

## Building

Needs JDK 17 or newer and the Android SDK (platform 36). The voice models aren't in git: the build downloads them from a
fixed revision and checks their SHA-256.

    ./gradlew assembleDebug                 # for phones and emulators
    ./gradlew assembleRelease               # arm64 phones; signed if undertone.keystore exists
    ./gradlew testDebugUnitTest             # voice engine
    ./gradlew connectedDebugAndroidTest     # file formats and video, on a phone or emulator

    # Optional checks, switched on by naming a folder. UNDERTONE_CLONE and UNDERTONE_DOWNLOAD are explained in CloneTest.kt.
    UNDERTONE_SCREENS=/some/folder ./gradlew testDebugUnitTest --tests '*ScreensTest*' -Proborazzi.test.record=true

## Where things are

| Folder | |
|---|---|
| `engine/` | The streaming voice model, melody transfer, dynamics, spectrograms. Plain Kotlin, tested on a desktop |
| `live/` | Microphone loop, background service, file conversion |
| `clone/` | Choosing the best moments of a long clip and learning the voice |
| `media/` | Reading any sound or video file, writing sound, rebuilding videos |
| `calls/` and `assets/calls/mic.js` | The call browser and the script that stands in for the microphone |
| `ui/` | Screens |

[How the original Abox works](docs/how-abox-works.md) · [Licences](docs/licenses/README.md)
