# wearout-texts

Runs on Sailfish OS beside Amazfish and lets the WearOut watch app send texts.

- **Bluetooth:** uses its own characteristics on the watch, so its data never
  mixes with Amazfish's. Only a paired device is accepted.
- **Replies:** Sailfish puts a Reply action on each text notification. The
  helper reads the number from it and tells the watch which notifications can
  be answered.
- **Sending:** calls `sendMessage` of `org.sailfishos.Messages`, the same call
  as that Reply action, then checks the message history for the outcome.
- **People:** reads recent chats and contacts from Sailfish's databases,
  read-only.
- **Limits:** 20 texts per 10 minutes, 1000 characters each.

Logs (`journalctl -u wearout-texts`) hold no names, numbers or message text.

## Build

`go test ./...` needs `dbus-daemon`. To build for the phone with
[Zig](https://ziglang.org) as the C compiler:

```sh
CGO_ENABLED=1 GOOS=linux GOARCH=arm64 CC="zig cc -target aarch64-linux-musl" \
  go build -trimpath -ldflags '-s -w -linkmode external -extldflags "-static -s"' -o wearout-texts .
```
