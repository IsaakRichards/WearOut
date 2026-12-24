package main

import (
	"bytes"
	"context"
	"errors"
	"log"
	"strings"
	"sync"
	"time"

	"github.com/godbus/dbus/v5"
)

const (
	uuidToWatch   = "8d53f002-6c1e-4b7a-9d0a-5745415254f5"
	uuidFromWatch = "8d53f003-6c1e-4b7a-9d0a-5745415254f5"

	bluez        = "org.bluez"
	ifaceDevice  = "org.bluez.Device1"
	ifaceService = "org.bluez.GattService1"
	ifaceChar    = "org.bluez.GattCharacteristic1"
	propsChanged = "org.freedesktop.DBus.Properties.PropertiesChanged"

	maxLine = 64 * 1024
)

var errNoWatch = errors.New("the watch is not connected")

type objects map[dbus.ObjectPath]map[string]map[string]dbus.Variant

// Link is the connection to the watch app, one JSON message per line.
type Link struct {
	OnReady func()
	OnGone  func()
	OnLine  func(line []byte)

	bus    *dbus.Conn
	buffer []byte // Run only

	mu       sync.Mutex // guards the fields below
	device   dbus.ObjectPath
	incoming dbus.ObjectPath
	outgoing dbus.ObjectPath
	chunk    int

	writing sync.Mutex // keeps the packets of one message together
}

func NewLink(bus *dbus.Conn) *Link { return &Link{bus: bus} }

func (l *Link) Run() error {
	signals := make(chan *dbus.Signal, 1024)
	l.bus.Signal(signals)
	for _, match := range [][]dbus.MatchOption{
		{dbus.WithMatchSender(bluez), dbus.WithMatchInterface("org.freedesktop.DBus.Properties"),
			dbus.WithMatchPathNamespace("/org/bluez")},
		{dbus.WithMatchSender(bluez), dbus.WithMatchInterface("org.freedesktop.DBus.ObjectManager")},
	} {
		if err := l.bus.AddMatchSignal(match...); err != nil {
			return err
		}
	}

	scan := time.NewTimer(0)
	for {
		select {
		case s, ok := <-signals:
			if !ok {
				return errors.New("the system bus closed")
			}
			if l.signal(s) {
				scan.Reset(time.Second) // several changes arrive together
			}
		case <-scan.C:
			if l.connect() {
				scan.Reset(10 * time.Second)
			}
		}
	}
}

// signal reports whether the watch may have come or gone.
func (l *Link) signal(s *dbus.Signal) bool {
	if strings.HasPrefix(s.Name, "org.freedesktop.DBus.ObjectManager.") {
		return true
	}
	if s.Name != propsChanged || len(s.Body) < 2 {
		return false
	}
	iface, _ := s.Body[0].(string)
	changed, _ := s.Body[1].(map[string]dbus.Variant)
	switch iface {
	case ifaceChar:
		l.mu.Lock()
		ours := s.Path == l.incoming && l.incoming != ""
		l.mu.Unlock()
		if value, ok := changed["Value"].Value().([]byte); ok && ours {
			l.receive(value)
		}
	case ifaceDevice:
		if up, ok := changed["Connected"].Value().(bool); ok && !up {
			l.drop(s.Path)
		}
		_, connected := changed["Connected"]
		_, resolved := changed["ServicesResolved"]
		return connected || resolved
	}
	return false
}

func (l *Link) receive(value []byte) {
	l.buffer = append(l.buffer, value...)
	for {
		i := bytes.IndexByte(l.buffer, '\n')
		if i < 0 {
			break
		}
		line := bytes.TrimSpace(l.buffer[:i])
		l.buffer = append([]byte(nil), l.buffer[i+1:]...)
		if len(line) > 0 {
			go l.OnLine(line)
		}
	}
	if len(l.buffer) > maxLine {
		l.buffer = nil
	}
}

func (l *Link) drop(device dbus.ObjectPath) {
	l.mu.Lock()
	defer l.mu.Unlock()
	if device == l.device && device != "" {
		l.device, l.incoming, l.outgoing = "", "", ""
		log.Print("Watch disconnected")
		go l.OnGone()
	}
}

// connect subscribes to the watch if it is there. It returns true if it should be tried again soon.
func (l *Link) connect() bool {
	l.mu.Lock()
	connected := l.incoming != ""
	l.mu.Unlock()
	if connected {
		return false
	}

	var all objects
	if err := l.call("/", "org.freedesktop.DBus.ObjectManager.GetManagedObjects").Store(&all); err != nil {
		log.Print("Bluetooth service: ", err)
		return true
	}
	for path, interfaces := range all {
		char, ok := interfaces[ifaceChar]
		if !ok || text(char["UUID"]) != uuidFromWatch {
			continue
		}
		service, _ := char["Service"].Value().(dbus.ObjectPath)
		device, _ := all[service][ifaceService]["Device"].Value().(dbus.ObjectPath)
		state := all[device][ifaceDevice]
		if !yes(state["Connected"]) || !yes(state["Paired"]) { // never take orders from a stranger
			continue
		}
		outgoing, chunk := partner(all, service)
		if outgoing == "" {
			continue
		}

		l.mu.Lock()
		l.device, l.incoming, l.outgoing, l.chunk = device, path, outgoing, chunk
		l.mu.Unlock()
		l.buffer = nil
		err := l.call(path, ifaceChar+".StartNotify").Err
		if err != nil && !yes(char["Notifying"]) {
			log.Print("Subscribing failed: ", err)
			l.drop(device)
			return true
		}
		log.Print("Watch connected")
		go l.OnReady()
		return false
	}
	return false
}

func partner(all objects, service dbus.ObjectPath) (dbus.ObjectPath, int) {
	for path, interfaces := range all {
		char, ok := interfaces[ifaceChar]
		if !ok || text(char["UUID"]) != uuidToWatch || char["Service"].Value() != any(service) {
			continue
		}
		chunk := 20 // safe for every connection
		if mtu, ok := char["MTU"].Value().(uint16); ok && mtu > 23 {
			chunk = min(int(mtu)-3, 244)
		}
		return path, chunk
	}
	return "", 0
}

// Send writes one line to the watch.
func (l *Link) Send(line []byte) error {
	l.writing.Lock()
	defer l.writing.Unlock()
	l.mu.Lock()
	path, chunk := l.outgoing, l.chunk
	l.mu.Unlock()
	if path == "" {
		return errNoWatch
	}
	options := map[string]dbus.Variant{"type": dbus.MakeVariant("request")}
	for data := append(line, '\n'); len(data) > 0; {
		n := min(len(data), chunk)
		if err := l.call(path, ifaceChar+".WriteValue", data[:n], options).Err; err != nil {
			return err
		}
		data = data[n:]
	}
	return nil
}

// call gives up after a while, so a stalled Bluetooth service cannot hang the helper.
func (l *Link) call(path dbus.ObjectPath, method string, args ...any) *dbus.Call {
	ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
	defer cancel()
	return l.bus.Object(bluez, path).CallWithContext(ctx, method, 0, args...)
}

func text(v dbus.Variant) string { s, _ := v.Value().(string); return strings.ToLower(s) }
func yes(v dbus.Variant) bool    { b, _ := v.Value().(bool); return b }
