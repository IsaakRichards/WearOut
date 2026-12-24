# WearOut watch bridge

A Wear OS app that makes the watch speak the Bangle.js protocol, so the stock
[Amazfish](https://github.com/piggz/harbour-amazfish) app on Sailfish OS can
use it. No Google companion app, no phone-side changes.

**Status: v0.2.0, pairing works on a OnePlus Watch 4 with a Commodore Callback.** The protocol code has unit tests; the
Bluetooth side still has to be proven on a real OnePlus Watch 4.

## What works in this version

| From the phone | From the watch |
|---|---|
| Notifications | Battery level |
| Incoming calls | Answer on phone / reject |
| Track title and artist | Play/pause, previous, next |
| | Find phone |
| Contacts and recent chats* | Replies, new texts and drafts* |

\* Needs the helper in [`phone/texts`](../phone/texts). Everything else works
with Amazfish alone.

Weather, fitness data, calendar and alarms are not passed on.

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

Do this once. The bond survives a phone reboot.

1. On the watch, turn Bluetooth on, open WearOut, tap *Start bridge* and allow
   the permissions. The watch's Bluetooth name becomes `Bangle.js Watch4`
   until you tap *Stop bridge*.
2. **Commodore Callback only:** install `phone/lekick` and its service. Without
   it, LE links open but carry no data. See the notes in `phone/lekick.c`.
   As root, after building `lekick`:

   ```sh
   mkdir -p /usr/local/bin
   cp lekick /usr/local/bin/
   cp lekick.service /etc/systemd/system/
   systemctl daemon-reload
   systemctl enable --now lekick
   ```
3. On the phone, as root, switch classic Bluetooth off for the pairing. The
   watch uses one address for both kinds, and BlueZ would try classic first.
   In `bluetoothctl` (package `bluez5-tools`):

   ```
   menu mgmt
   select 1
   power off
   bredr off
   power on
   back
   default-agent
   ```

   `select` takes the number from `hci0`, `hci1` and so on. Leave it open.
4. In Amazfish choose *Pair with watch* and scan. When the watch appears, tap
   *Pair phone* on the watch, then tap the watch in Amazfish. Answer `yes` in
   `bluetoothctl` and accept on the watch if asked.
5. Check that the bond was saved. This must list `[PeripheralLongTermKey]`:

   ```sh
   grep '^\[' /var/lib/bluetooth/*/WATCH_ADDRESS/info
   ```
6. Reboot the phone to get classic Bluetooth back.

Afterwards use *connect* in Amazfish. *Pair with watch* deletes the bond. To
pair again, first forget the phone in the watch's Bluetooth settings.

## Texting

1. Build the helper as described in `phone/texts/README.md`, or take a ready
   binary, and install it on the phone as root:

   ```sh
   mkdir -p /usr/local/bin
   cp wearout-texts /usr/local/bin/
   chmod +x /usr/local/bin/wearout-texts
   cp wearout-texts.service /etc/systemd/system/
   systemctl daemon-reload
   systemctl enable --now wearout-texts
   ```
2. The watch's log should say "Texting ready". If it does not, turn Bluetooth
   off and on once on the phone, so that it notices the new service.

A text only goes out when you tap *Send* with the recipient and words on
screen. If the phone is out of reach the text stays as a draft and is never
sent later by itself. If the link drops halfway, the watch says so, and
sending the same text again cannot make the phone send it twice.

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
