# Offbeat

An Android app for Bose earbuds that can switch noise cancelling completely off. No Bose app, no
account, and no internet permission, so nothing can leave the phone on its own.

![Offbeat with ANC off, on newer buds, and the bud check](../docs/media/offbeat.png)

## What it does

- **Off, ANC or Ambient**, in the app or from a quick settings tile
- **Start with ANC off** each time the buds connect (off until you turn it on)
- Modes and starred modes, immersive audio, equalizer
- Hold shortcuts, touch controls, in-ear detection
- Two devices at once, own voice on calls, battery of each bud and the case
- **Bud check**: reads what your buds support and gives you text to copy, without serial numbers,
  Bluetooth addresses or mode names you typed

In English and Spanish, with four looks.

## How Off works

Bose's own Quiet and Aware modes both keep the noise cancelling hardware running. Offbeat asks the
buds which switch they have, and never shows an Off that isn't one:

| Buds | Way to switch off | Tested |
|---|---|---|
| QC Ultra Earbuds, 1st gen (`0x4072`) | A saved mode named "Off" with its ANC byte at 0 | Reads known from real buds, **the write is not tried yet** |
| QC Ultra Earbuds, 2nd gen (`0x4062`) and headphones, 2nd gen (`0x4082`) | ANC byte in the live settings `[31.10]` | Layout known from bosectl, not tried with this app |
| NC Headphones 700 (`0x4024`) | Flag in `[1.5]` | Not tried with this app |
| QC Earbuds, QC Earbuds II, QC45, QC Headphones | None, so Off is greyed out | |

On 1st gen buds the app asks before it saves the "Off" mode. It goes in an empty slot, checks right
before writing that the slot is still empty, and never replaces a mode you made. If the buds save it
with ANC still on, it is removed again and the app says so. **Remove the Off mode from my buds**
undoes it.

Per-model facts are all in [`Models.kt`](app/src/main/kotlin/app/offbeat/bmap/Models.kt). The
commands the app may send are listed in `Allowed` in
[`Session.kt`](app/src/main/kotlin/app/offbeat/bmap/Session.kt). Firmware, pairing, factory reset and
sign-in commands are not on it.

## Using it

1. Pair the buds in Android's Bluetooth settings, Android 8.0 or newer.
2. Close the Bose app. Buds take one control connection at a time.
3. Open Offbeat and allow Nearby devices.

If something doesn't work, **Check what my buds support** at the bottom has the answers your buds
gave, ready to copy.

## Building

```bash
cd android
./gradlew testReleaseUnitTest assembleRelease
```

Needs JDK 17 or newer and the Android SDK. The app uses only Android and the Kotlin standard library.
The tests run the protocol and the real screens against simulated buds, no Bluetooth needed.

Release builds are signed with the keystore in `OFFBEAT_KEYSTORE` and `OFFBEAT_KEYSTORE_PASSWORD`,
or a debug key without them. To publish from GitHub, add the repository secrets
`OFFBEAT_KEYSTORE_BASE64` and `OFFBEAT_KEYSTORE_PASSWORD`, then run the **Android app** workflow with
Publish ticked.

## Credits

The BMAP protocol was worked out by [bosectl](https://github.com/aaronsb/bosectl), and the first
Android app here by [Quiet Rebellion](https://github.com/MadEyez/quietrebellion), both MIT. What 1st
gen buds answer comes from notes by [Perch](https://github.com/remon-nomer66/perch).

Unofficial. Not made or endorsed by Bose.
