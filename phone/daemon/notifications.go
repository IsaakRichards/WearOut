package main

import (
	"encoding/base64"
	"encoding/binary"
	"errors"
	"strings"
	"unicode/utf16"

	"github.com/godbus/dbus/v5"
)

const (
	messages     = "org.sailfishos.Messages"
	actionPrefix = "x-nemo-remote-action-"
)

// Person is someone who can be texted, and the SIM account to use.
type Person struct {
	Name    string `json:"n"`
	To      string `json:"to"`
	Account string `json:"acct,omitempty"`
}

// WatchTexts reports each new text, found by the Reply action Sailfish puts on it.
func WatchTexts(found func(notification uint32, from Person)) error {
	bus, err := dbus.SessionBusPrivate()
	if err != nil {
		return err
	}
	if err := bus.Auth(nil); err != nil {
		return err
	}
	if err := bus.Hello(); err != nil {
		return err
	}
	rules := []string{
		"type='method_call',interface='org.freedesktop.Notifications',member='Notify'",
		"type='method_return',sender='org.freedesktop.Notifications'",
	}
	if err := bus.BusObject().Call("org.freedesktop.DBus.Monitoring.BecomeMonitor", 0, rules, uint32(0)).Err; err != nil {
		return err
	}
	seen := make(chan *dbus.Message, 256)
	bus.Eavesdrop(seen)

	type call struct {
		sender string
		serial uint32
	}
	waiting := map[call]Person{} // the notification's number comes with the reply
	for m := range seen {
		switch m.Type {
		case dbus.TypeMethodCall:
			if from, ok := textSender(m.Body); ok {
				if len(waiting) > 100 {
					clear(waiting)
				}
				sender, _ := m.Headers[dbus.FieldSender].Value().(string)
				waiting[call{sender, m.Serial()}] = from
			}
		case dbus.TypeMethodReply:
			sender, _ := m.Headers[dbus.FieldDestination].Value().(string)
			serial, _ := m.Headers[dbus.FieldReplySerial].Value().(uint32)
			from, ok := waiting[call{sender, serial}]
			if !ok || len(m.Body) == 0 {
				continue
			}
			delete(waiting, call{sender, serial})
			if id, ok := m.Body[0].(uint32); ok {
				found(id, from)
			}
		}
	}
	return errors.New("the session bus closed")
}

func textSender(notify []any) (Person, bool) {
	if len(notify) < 7 {
		return Person{}, false
	}
	summary, _ := notify[3].(string)
	hints, _ := notify[6].(map[string]dbus.Variant)
	for name, hint := range hints {
		value, _ := hint.Value().(string)
		part := strings.Fields(value) // service path interface method arguments...
		if !strings.HasPrefix(name, actionPrefix) || len(part) < 6 || part[0] != messages || part[3] != "sendMessage" {
			continue
		}
		account, ok1 := qtString(part[4])
		to, ok2 := qtString(part[5])
		if ok1 && ok2 && isPhoneAccount(account) && isNumber(to) {
			return Person{Name: summary, To: to, Account: account}, true
		}
	}
	return Person{}, false
}

// qtString reads a QString that Qt stored as a QVariant and encoded in base64.
func qtString(encoded string) (string, bool) {
	b, err := base64.StdEncoding.DecodeString(encoded)
	if err != nil || len(b) < 9 || binary.BigEndian.Uint32(b) != 10 { // 10 is QMetaType::QString
		return "", false
	}
	size := binary.BigEndian.Uint32(b[5:])
	b = b[9:]
	if uint64(size) != uint64(len(b)) || size%2 != 0 {
		return "", false
	}
	units := make([]uint16, size/2)
	for i := range units {
		units[i] = binary.BigEndian.Uint16(b[2*i:])
	}
	return string(utf16.Decode(units)), true
}
