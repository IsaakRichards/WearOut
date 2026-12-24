// wearout-texts lets the WearOut watch app send texts through Sailfish OS.
//
// It runs beside Amazfish and uses its own Bluetooth characteristics, so the
// two never mix their data. Texts go out through Sailfish's Messages app, which
// also keeps them in the message history. Logs never hold names, numbers or text.
package main

import (
	"log"
	"os"
	"path/filepath"

	"github.com/godbus/dbus/v5"
)

func main() {
	log.SetFlags(0) // the journal adds the time

	system, err := dbus.ConnectSystemBus()
	if err != nil {
		log.Fatal("System bus: ", err)
	}
	session, err := dbus.ConnectSessionBus()
	if err != nil {
		log.Fatal("Session bus (it appears once the phone is unlocked): ", err)
	}

	home, err := os.UserHomeDir()
	if err != nil {
		log.Fatal(err)
	}
	data := filepath.Join(home, ".local/share")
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
	link.OnLine = helper.Handle

	go func() {
		if err := WatchTexts(helper.CanReply); err != nil {
			log.Fatal("Watching notifications: ", err)
		}
	}()
	log.Print("Waiting for the watch")
	log.Fatal("Bluetooth: ", link.Run())
}
