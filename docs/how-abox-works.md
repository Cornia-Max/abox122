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

The zips lack the native libraries that do the work (the container, the pitch shifter and the neural engine). Without
them the decompiled code has nothing to run.

## What Undertone does instead

| | Abox | Undertone |
|---|---|---|
| Changing the voice | Pitch shift, or fixed closed voices | An open streaming voice model that rebuilds speech in the new voice |
| Cloning | None | From any sound or video file up to an hour |
| Getting into calls | Runs copied apps in a container and hooks their microphone | Opens the call's website inside the app and hands it the new voice as its microphone |
| Files | None found | Sound and video in, same kind out |
| Account, adverts, tracking | Yes | None |

Running copied apps was left out on purpose: people have to sign in to their real accounts inside someone else's
container, and it breaks whenever Android or the copied app changes. The cost is that the separate Discord app can't
use the voice; Discord's website, opened inside Undertone, can.
