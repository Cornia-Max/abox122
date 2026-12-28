# How the original Abox works

Notes from reading the decompiled code (`smali.zip`) and resources (`assets.zip`) in `Cornia-Max/Abox`. The archives
were read, never run. Undertone shares none of Abox's code, pictures, sounds or models.

## The trick

Abox (`com.abox.apps`) is a virtual phone inside a phone. It installs a *copy* of Discord, WhatsApp and so on into its
own container ("vlite"), so the copy runs as part of Abox instead of as a separate Android app. Because the copy lives
in Abox's own process, Abox can hook the native recording functions it uses:

1. The copied app asks Android for microphone audio (`AudioRecord` or `MediaRecorder`).
2. Abox's hook catches the call (`Native.registerAudioRecordCallback`, `AudioTransform.onAudioRecordRead`).
3. The samples go through a voice engine and are written back into the app's buffer.

### 32-bit and 64-bit

Abox does not turn a 32-bit app into a 64-bit one. It carries its own engine twice (`vlitecore` + `32` or `64`, picked in
`o/cr.setDefaultImpl`) and two small program loaders, `libpreload32.so` and `libpreload64.so`, which `o/cp` unpacks and
makes executable so that a copy of either kind can start. Its voice engine (`libaudiotransform.so`) loads *inside* the
copied app's process, and a process can only load code of its own kind. That is why Abox hides apps that don't match.

### The second route

If an app opens a second microphone at another sample rate, Abox sends the sound to a helper process and back
(`content://com.abox.audiotransfer.api`, `init_voice_transfer`, `IVoiceCallback.transfer`). Its logs call the two ways
"init origin process" and "init remote process".

## The voices

| Engine | What it does | How it sounds |
|---|---|---|
| SoundTouch pitch shift | Moves the whole voice up or down | The robotic or chipmunk effect |
| "Dubbing" / VCEngine (`com.virch.aboooox.sdk`) | A closed neural converter with fixed voices | More natural, but only the voices it ships |

The neural engine picks a voice by number (3, 6, 8, 10, 15, 30, 32, 33, 35 to 39, 41, matching the `id_*.wav` demos).
There is no code that learns a new voice from a clip.

## What else is in there

Login and VIP levels, PayPal, AppLovin adverts, Amplitude analytics, calls to `analysis.gboxlab.com`, and a leftover
test address at `cs-wspace01.vmos.cn:28080`.

## Why it couldn't simply be rebuilt

The zips lack the native libraries that do the work (the container, the pitch shifter and the neural engine), and 3,313
classes that the code refers to. Without them the decompiled code has nothing to run.

## What Undertone does instead

| | Abox | Undertone |
|---|---|---|
| Changing the voice | Pitch shift, or fixed closed voices | An open streaming voice model that rebuilds speech in the new voice |
| Cloning | None | From any sound or video file up to an hour |
| Getting into other apps | Runs copies in a container and hooks their microphone while they run | Makes a voice-ready copy that Android installs like any other app. Calling websites also open inside Undertone |
| 32-bit and 64-bit apps | Two engines, and apps of the wrong kind are hidden | One engine in Undertone's own process, so both kinds work |
| Files | None found | Sound and video in, same kind out |
| Account, adverts, tracking | Yes | None |

## How a voice-ready copy works

1. Undertone reads the installed app's own package. It looks through the code for the places that read the microphone
   (`AudioRecord.read`) and points those at a small class of its own, `app.undertone.guest.Mic`. Nothing else is changed:
   the original code file stays in the package byte for byte, with the few rewritten classes placed in front of it.
2. The copy is signed with a key made on the phone. Android only installs it once the original has been removed.
3. When the copy reads its microphone, `Mic` passes the sound to Undertone over Android's own app-to-app channel
   (Binder) and puts the answer in the app's buffer. If Undertone stops in the middle of a call, the app gets silence
   rather than your real voice.
4. Undertone only answers apps carrying the signature from step 2.

The voice engine never enters the other app, so it doesn't matter whether that app is 32-bit or 64-bit.

What this can't reach: apps that read the microphone only from native code, voice notes made with `MediaRecorder`, and
apps that check their own signature and refuse to run. Undertone says so before anything is removed when it can tell;
a signature check inside the app only shows once the copy is opened.
