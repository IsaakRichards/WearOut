// wearoutd is the phone's side of the WearOut watch app.
//
// It uses its own Bluetooth characteristics, so it can run beside Amazfish.
// Texts go out through Sailfish's Messages app, which also keeps them in the
// message history. Logs never hold names, numbers or text.
package main

import (
	"io"
	"log"
	"os"
	"path/filepath"

	"github.com/godbus/dbus/v5"
)

var version = "dev" // set by the build

func main() {
	home, err := os.UserHomeDir()
	if err != nil {
		log.Fatal(err)
	}
	data := filepath.Join(home, ".local/share")
	journal := &LogFile{Path: filepath.Join(data, "harbour-wearout/wearoutd.log")}
	log.SetFlags(log.Ldate | log.Ltime)
	log.SetOutput(io.MultiWriter(os.Stderr, journal))

	system, err := dbus.ConnectSystemBus()
	if err != nil {
		log.Fatal("System bus: ", err)
	}
	session, err := dbus.ConnectSessionBus()
	if err != nil {
		log.Fatal("Session bus (it appears once the phone is unlocked): ", err)
	}

	store := &Store{
		History: filepath.Join(data, "commhistory/commhistory.db"),
		Contacts: []string{
			filepath.Join(data, "system/privileged/Contacts/qtcontacts-sqlite/contacts.db"),
			filepath.Join(data, "system/Contacts/qtcontacts-sqlite/contacts.db"),
		},
	}

	link := NewLink(system)
	helper := NewHelper(link, session, store)
	link.OnReady = helper.Ready
	link.OnGone = helper.Gone
	link.OnLine = helper.Handle

	control := &Control{helper: helper, log: journal, system: system,
		updater: NewUpdater(version, filepath.Join(home, "Downloads"))}
	if err := control.Serve(session); err != nil {
		log.Fatal("App interface: ", err)
	}

	go func() {
		if err := WatchTexts(helper.CanReply); err != nil {
			log.Fatal("Watching notifications: ", err)
		}
	}()
	log.Print("WearOut ", version, " is waiting for the watch")
	log.Fatal("Bluetooth: ", link.Run())
}
