# Offbeat

An Android app for Bose earbuds that gets as close to noise cancelling off as your buds allow. No
Bose app, no account, and no internet permission, so nothing can leave the phone on its own.

![Offbeat halfway on 1st gen buds, sleep mode with a napping chihuahua, and the bud check](../docs/media/offbeat.png)

## What it does

- **Off, ANC or Ambient**, in the app or from a quick settings tile
- **Halfway** in place of Off on buds that can't switch it off, with a level you can move
- **Sleep**: turns the ANC to your sleep level, fades the music out over the last minute, pauses it
  and puts the volume back. Works with any player and with the screen off
- **Sleep sounds** made on the phone: brown noise, pink noise and rain, until the timer ends or all night
- A mode of your choice each time the buds connect (off until you pick one)
- Home screen widget, app shortcuts, a second tile for Sleep, and a low battery warning
- Modes and starred modes, immersive audio, equalizer
- Hold shortcuts, touch controls, in-ear detection
- Two devices at once, own voice on calls, battery of each bud, and the case on buds that report it (1st gen Ultra Earbuds don't seem to)
- **Bud check**: reads what your buds support and gives you text to copy, without serial numbers,
  Bluetooth addresses or mode names you typed

In English and Spanish, with four looks.

## How Off works

Bose's own Quiet and Aware modes both keep the noise cancelling hardware running. Offbeat asks the
buds which switch they have, and never shows an Off that isn't one:

| Buds | First button | Tested |
|---|---|---|
| QC Ultra Earbuds, 1st gen (`0x4072`) | **Halfway**. They say they have no ANC switch in `[31.2]`, and ignore a mode with its ANC byte at 0 | Modes and Halfway work on a real pair with firmware 4.9.32 |
| QC Ultra Earbuds, 2nd gen (`0x4062`) and headphones, 2nd gen (`0x4082`) | **Off**, the ANC byte in the live settings `[31.10]` | Layout known from bosectl, not tried with this app |
| NC Headphones 700 (`0x4024`) | **Off**, a flag in `[1.5]` | Not tried with this app |
| QC Earbuds, QC Earbuds II, QC45, QC Headphones | **Halfway**, they have no ANC switch | Not tried with this app |

Halfway is a mode saved on the buds between ANC and Ambient, with immersive audio and wind block off.
It starts in the middle, and the level slider moves it. The app asks before it saves the mode, puts
it in an empty slot, checks right before writing that the slot is still empty, and never replaces a
mode you made. **Remove the halfway mode from my buds** undoes it.

If a firmware ever adds the ANC switch, the buds say so in `[31.2]` and the app offers a real Off.

Per-model facts are all in [`Models.kt`](app/src/main/kotlin/app/offbeat/bmap/Models.kt). The
commands the app may send are listed in `Allowed` in
[`Session.kt`](app/src/main/kotlin/app/offbeat/bmap/Session.kt). Firmware, pairing, factory reset and
sign-in commands are not on it.

## Using it

1. Pair the buds in Android's Bluetooth settings, Android 8.0 or newer.
2. Close the Bose app. Buds take one control connection at a time.
3. Open Offbeat and allow Nearby devices.

If something doesn't work, **Check what my buds support** at the bottom has the answers your buds
gave, ready to copy. If the app crashes, it shows what went wrong with a Copy button.

## From Tasker and other apps

Switch on **Let other apps trigger Offbeat** first. Then send the action `app.offbeat.DO` to the package
`app.offbeat`, with a text extra `do` set to `sleep`, `stop`, `quiet`, `anc` or `ambient`. `sleep` also
takes a whole number `minutes`.

```bash
adb shell am broadcast -a app.offbeat.DO -p app.offbeat --es do sleep --ei minutes 45
```

Send it as a broadcast for the modes. For `sleep`, send it to an **activity** instead if Android blocks
it, because apps in the background may not always start a timer.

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
