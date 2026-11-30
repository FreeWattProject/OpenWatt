# OpenSimmer releases

Download from the [Releases page](../../releases). This file says what each download is and how to
set it up.

## v0.1.0 (first public release, preview)

The protocol and the planner have run several real cooks, driven from the Python tools in
`tools/spike/`. The Android and desktop apps work against the demo cooker but have not yet
controlled a real cooker. If you try that, please report what happens.

### What works

- Controls an Anova Precision Cooker Mini over Bluetooth: start, set temperature, stop, timer.
- Turbo mode, which plans a hotter start and drops the water back to your target, with no probe.
- Pasteurization times checked against Baldwin's published tables.
- A demo cooker, so you can try everything with no hardware.

### Known limits

- Only the Mini is supported. The Nano and the original A2/A3 are not.
- Every measurement so far comes from one Mini in one 6 L pot. Your pot will behave differently,
  and the bath model learns it during preheat.
- The desktop app uses the first Bluetooth adapter only (`hci0`).
- Alarms show inside the app window. The desktop app sends no system notifications yet.

## Android

1. Download the APK from the release.
2. On your phone, allow installs from your browser or file manager, then open the APK.
3. Close the official Anova app first. The cooker accepts only one connection at a time.

The app has no internet permission. It needs Bluetooth, plus location on older Android versions,
because Android requires location for Bluetooth scanning there.

## Linux desktop

Needs Java 17 or newer and BlueZ (`bluetoothctl` and `busctl`). Most desktop distros ship both.

```bash
git clone <this repo> && cd opensimmer
./gradlew :desktop:run
```

The first time you connect, the app pairs with the cooker through `bluetoothctl`. Settings are
saved in `~/.config/openjoule/prefs.properties`.

## Command line

```bash
./gradlew :cli:installDist
cli/build/install/cli/bin/cli plan --thickness 30 --weight 400 --target 55
cli/build/install/cli/bin/cli fit-bath my-cook.csv --heater 850 --litres 6
```

`plan` prints a Turbo plan. `fit-bath` learns your pot from a logged cook.

## Before you cook

This is experimental software. Use a thermometer until you trust your setup. Read the patent, food safety and
license sections in the [main README](../README.md). Commercial use needs a paid license.
