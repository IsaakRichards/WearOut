package main

import (
	"encoding/json"
	"errors"
	"time"

	"github.com/godbus/dbus/v5"
)

const (
	controlName = "io.github.isaakrichards.WearOut"
	controlPath = "/io/github/isaakrichards/WearOut"
	fixUnit     = "/org/freedesktop/systemd1/unit/wearout_2dlekick_2eservice"
)

// Control is what the app on the phone talks to. Answers are JSON.
type Control struct {
	helper  *Helper
	log     *LogFile
	updater *Updater
	system  *dbus.Conn
}

func (c *Control) Serve(bus *dbus.Conn) error {
	names := map[string]string{"Status": "status", "CheckUpdate": "checkUpdate", "Download": "download",
		"PhoneLog": "phoneLog", "WatchLog": "watchLog"}
	if err := bus.ExportWithMap(c, names, controlPath, controlName); err != nil {
		return err
	}
	reply, err := bus.RequestName(controlName, dbus.NameFlagDoNotQueue)
	if err == nil && reply != dbus.RequestNameReplyPrimaryOwner {
		err = errors.New("another copy is running")
	}
	return err
}

func (c *Control) Status() (string, *dbus.Error) {
	watch, watchVersion, lastText := c.helper.State()
	b, _ := json.Marshal(map[string]any{
		"version":      c.updater.Version,
		"watch":        watch,
		"watchVersion": watchVersion,
		"lastText":     lastText,
		"problems":     c.problems(),
		"update":       c.updater.State(),
	})
	return string(b), nil
}

func (c *Control) problems() []string {
	list := []string{}
	state, err := c.system.Object("org.freedesktop.systemd1", fixUnit).
		GetProperty("org.freedesktop.systemd1.Unit.ActiveState")
	if s, _ := state.Value().(string); err == nil && s != "active" {
		list = append(list, "The Bluetooth fix is not running")
	}
	if _, err := c.helper.store.LastEvent(); err != nil {
		list = append(list, "Message history can't be read")
	}
	if _, err := c.helper.store.contacts(); err != nil {
		list = append(list, "Contacts can't be read")
	}
	return list
}

// CheckUpdate returns at once. Status tells how it goes.
func (c *Control) CheckUpdate() *dbus.Error {
	go func() {
		if v := c.updater.Check(); v != "" {
			c.helper.OfferUpdate(v)
		}
	}()
	return nil
}

func (c *Control) Download() *dbus.Error {
	go c.updater.Download()
	return nil
}

func (c *Control) PhoneLog() (string, *dbus.Error) { return c.log.Tail(150), nil }

func (c *Control) WatchLog() (string, *dbus.Error) {
	return c.helper.WatchLog(10 * time.Second), nil
}
