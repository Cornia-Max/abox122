# abox122: Undertone

An Android voice changer that rebuilds your speech in another voice instead of shifting its pitch. It works live, on
sound and video files, and inside other apps that use the microphone. Everything runs on the phone.

<img src="docs/screens/live_on.png" width="200"> <img src="docs/screens/convert_working.png" width="200"> <img src="docs/screens/voices.png" width="200"> <img src="docs/screens/clone_working.png" width="200">

**[Download the app](apk/Undertone-1.3.apk)** (81 MB, for arm64 phones with Android 8 or newer). Read the [limits](#limits) before you
make another app voice-ready.

## What it does

- **Live.** Your voice comes out as another one about 0.3 seconds later on a phone that keeps up. The
  face on the screen is the voice: asleep when the microphone is off, and speaking with what other people hear.
- **Convert.** Pick any sound or video file the phone can play. A video comes back as the same video with the new voice.
- **Clone.** Learn a voice from a clip of up to an hour. Undertone takes out
  music, finds the cleanest moments and leaves out other people. Afterwards it listens to its own clone and says so when it
  doesn't sound like the person.
  It carries on with the screen off or without a connection for a while, and everything done so far is saved.
- **Blend.** Mix two voices into one that belongs to nobody.
- **Apps.** Make an installed app voice-ready, without root or a computer, and it hears the new voice as its microphone.
  Undertone lists every app that uses the microphone. [How that works](docs/how-abox-works.md#how-a-voice-ready-copy-works).
- **Calls in the browser.** Discord's website, Jitsi Meet or another calling site can also open inside Undertone.
- **Tune.** Keep your own melody and energy, change pitch, and silence the room between words. A speed test finds what
  suits the phone; quality, processor cores and extra delay can also be set by hand, and one button resets it all.

## Limits

- A voice-ready app replaces the normal one, so you sign in again and anything stored only on the phone is lost.
- Many apps, Discord included, forbid changed versions and may close accounts that use one.
- Notifications, Google sign-in and updates can stop working in a voice-ready app. Banking apps, some games and apps with
  Google Play's copy protection can't be made voice-ready at all. Voice notes in some apps keep your own voice.
- In Brazil, Indonesia, Singapore and Thailand, Google has limited installing apps from unregistered makers since
  30 September 2026, with more countries to follow. That covers Undertone and the copies it makes. Installing them there
  takes [Google's advanced route](https://developer.android.com/developer-verification/guides) in Developer options.
- Ordinary phone calls can't be changed. Android handles those itself.
- Loading Discord's website inside another app isn't something Discord officially supports.
- Sound is 16 kHz, like a good phone call rather than a studio recording.
- Converting a file replaces the whole soundtrack, so music and background sound are lost.
- The first clone downloads 413 MB.
- A clone sounds like the person, but isn't a copy. An independent speaker model rates two recordings of one person 0.96
  alike, two strangers 0.61, and a clone about 0.86 against the person it was made from (four readers, clean speech).
- Clones made from singing are poor, about 0.65 on that scale, even without any music. Use a clip of someone talking.
- Undertone can't tell who is speaking in a clip. It asks, and relies on an honest answer.

## What has been tested

- On an Android 13 emulator: making an app voice-ready and swapping it in through Android's own installer, then a real
  WebRTC call from that app. Its microphone carried the sound Undertone put there, and the phone's own microphone again
  once switched off. The same for the other ways of reading `AudioRecord` (16-bit, float, bytes, buffers, stereo).
  The finished 1.1 build was also used by hand from the Apps screen to the swapped-in app, with the real voice engine, but
  that emulator's microphone is silent, so only on a desktop has real speech gone through the link.
  In 1.2, a clone that was closed partway: it came back with everything it had, then finished its download with the screen
  off, the phone in deep sleep and the connection cut every 25 MB.
  In 1.3, taking the music out of twelve seconds of a song (from 2 dB of voice over music to 16).
  Converting a video from start to finish, live mode (in 1.0), and reading MP3, M4A, WAV, OGG, FLAC, MP4, WebM, MKV and MOV.
- On a desktop, with the app's own code: the voice engine, cloning from a messy ten-minute recording and from a
  high voice, taking the music out of two songs (11 to 13 dB cleaner), the cloning download with dropped, damaged and
  blocked connections, saved progress, and the call microphone through a real WebRTC connection.
- Not yet: a physical phone, the real Discord app or any other app from a store made voice-ready, a clone finished on
  Android (the emulator was too slow to complete one), calls inside Android's own web view (the emulator's is broken),
  or a signed-in Discord call.

## Building

Needs JDK 17 or newer and the Android SDK (platform 36). The voice models aren't in git: the build downloads them from a
fixed revision and checks their SHA-256.

    ./gradlew assembleDebug                 # for phones and emulators
    ./gradlew assembleRelease               # arm64 phones; signed if undertone.keystore exists
    ./gradlew testDebugUnitTest             # voice engine
    ./gradlew connectedDebugAndroidTest     # file formats and video, on a phone or emulator

    # The link to other apps: build the test calling app, install it, then run LinkOnPhoneTest
    ./gradlew :testcall:assembleDebug && adb install testcall/build/outputs/apk/debug/testcall-debug.apk

    # Optional checks, switched on by naming a folder. UNDERTONE_CLONE and UNDERTONE_DOWNLOAD are explained in CloneTest.kt.
    UNDERTONE_SCREENS=/some/folder ./gradlew testDebugUnitTest --tests '*ScreensTest*' -Proborazzi.test.record=true

## Where things are

| Folder | |
|---|---|
| `engine/` | The streaming voice model, melody transfer, dynamics, spectrograms. Plain Kotlin, tested on a desktop |
| `live/` | Microphone loop, background service, file conversion |
| `clone/` | Taking out music, choosing the best moments of a long clip, learning the voice and checking the result |
| `media/` | Reading any sound or video file, writing sound, rebuilding videos |
| `link/` and `src/guest/` | Making apps voice-ready, and the small piece of code that travels inside them |
| `calls/` and `assets/calls/mic.js` | The call browser and the script that stands in for the microphone |
| `ui/` | Screens. `Faces.kt` draws the voices |
| `testcall/` | A small WebRTC calling app, used only to test the link |

[How the original Abox works](docs/how-abox-works.md) · [Licences](docs/licenses/README.md)
