# WearOut for Sailfish OS

- `daemon/`: `wearoutd`, the link to the watch. Written in Go.
- `lekick.c`: fixes Bluetooth LE on the Commodore Callback 8020.
- `app/`: the app, in QML. It talks to the daemon over D-Bus.
- `harbour-wearout.spec`: packs all of it into one RPM.

Install the RPM from the
[latest release](https://github.com/IsaakRichards/WearOut/releases/latest) by
opening it on the phone. *Settings › Untrusted software* must be on. Later
versions come from *Check for updates* in the app. Sailfish asks before it
installs each one.

## Texting

- **Bluetooth:** the daemon uses its own characteristics on the watch, so its
  data never mixes with Amazfish's. Only a paired device is accepted.
- **Replies:** Sailfish puts a Reply action on each text notification. The
  daemon reads the number from it and tells the watch it can be answered.
- **Sending:** calls `sendMessage` of `org.sailfishos.Messages`, the same call
  as that Reply action, then checks the message history for the outcome.
- **People:** reads recent chats and contacts from Sailfish's databases,
  read-only.
- **Limits:** 20 texts per 10 minutes, 1000 characters each.

Logs hold no names, numbers or message text.

## Releasing

Raise `VERSION`, commit, and publish a release on GitHub whose tag has the same
number, such as `v0.3.0`. The *release* workflow then builds and tests both apps
and adds them to it, which takes a few minutes. The updaters check
each download against the SHA-256 that GitHub lists for it.

The watch app is signed with the public test key in this repository, so do not
install a copy from anywhere but the releases page.
