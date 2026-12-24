# WearOut watch bridge

A Wear OS app that makes the watch speak the Bangle.js protocol, so the stock
[Amazfish](https://github.com/piggz/harbour-amazfish) app on Sailfish OS can
use it. No Google companion app, no phone-side changes.

**Status: v0.1.1, pairing works on a OnePlus Watch 4 with a Commodore Callback.** The protocol code has unit tests; the
Bluetooth side still has to be proven on a real OnePlus Watch 4.

## What works in this version

| From the phone | From the watch |
|---|---|
| Notifications | Battery level |
| Incoming calls | Answer on phone / reject |
| Track title and artist | Play/pause, previous, next |
| | Find phone |

Weather, steps, heart rate, calendar and alarms are not done yet.

## Install

On the watch, enable *Developer options › ADB debugging* and *Wireless
debugging*, choose *Pair new device*, then on a computer:

```sh
adb pair WATCH_IP:PAIRING_PORT
adb connect WATCH_IP:PORT
adb install -r wearout-watch.apk
adb shell cmd deviceidle whitelist +io.github.isaakrichards.wearout
```

The last line stops the system from putting the app to sleep.

## Connect

1. Turn the watch's Bluetooth on. Open WearOut, tap *Start bridge* and allow
   the permissions. The watch's Bluetooth name becomes `Bangle.js Watch4`
   until you tap *Stop bridge*.
   On the Commodore Callback, first run `phone/lekick` as root (see the notes
   in `phone/lekick.c`). Without it, LE links open but carry no data.
2. On the phone, as root, switch classic Bluetooth off for the pairing. Both
   sides share one address and BlueZ would otherwise try classic Bluetooth,
   which the bridge does not use. In `bluetoothctl` (package `bluez5-tools`):

   ```
   menu mgmt
   select 1
   power off
   bredr off
   power on
   back
   default-agent
   ```

   `select` takes the number from `hci0`, `hci1` and so on.
3. Scan in Amazfish so that the watch is found, then tap *Pair phone* on the
   watch. It accepts a phone for two minutes.
4. In `bluetoothctl`, run `connect WATCH_ADDRESS` and answer `yes` if asked.
   `info WATCH_ADDRESS` must show `LE.Bonded: yes`.
5. Connect from Amazfish. The watch should show "Connected to Amazfish".
6. Reboot the phone to get classic Bluetooth back.

## Logs

The app's screen shows recent events, newest first. To save them all:

```sh
adb shell run-as io.github.isaakrichards.wearout cat files/bridge.log > bridge.log
```

Each "Service created" line without a "Service stopped" before it means the
system killed the app. Message contents are never logged.

## Build

`./gradlew assembleDebug` with JDK 17+ and Android SDK 36, or take the APK
from the *watch* workflow. Builds use the public test key in the repository,
so replace it before distributing the app.
