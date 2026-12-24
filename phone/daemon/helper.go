package main

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"log"
	"strings"
	"sync"
	"time"
	"unicode/utf8"

	"github.com/godbus/dbus/v5"
)

const (
	maxText       = 1000
	maxPerWindow  = 20 // a stuck watch must not run up a bill
	limitWindow   = 10 * time.Minute
	keepReplies   = 20
	repliesExpire = 24 * time.Hour
)

// Outcomes reported to the watch.
const (
	sent    = "sent"    // the network took it
	passed  = "passed"  // Messages has it, but has not said more
	failed  = "failed"  // it did not go out
	unknown = "unknown" // it may have gone out
)

type request struct {
	Type    string `json:"t"`
	ID      string `json:"id"`
	To      string `json:"to"`
	Account string `json:"acct"`
	Text    string `json:"text"`
	Query   string `json:"q"`
	Version string `json:"v"`
}

type result struct {
	Type  string `json:"t"`
	ID    string `json:"id"`
	State string `json:"state"`
	Why   string `json:"why,omitempty"`
}

type people struct {
	Type  string   `json:"t"`
	Query string   `json:"q"`
	List  []Person `json:"list"`
	Why   string   `json:"why,omitempty"`
}

type canReply struct {
	Type string `json:"t"`
	ID   uint32 `json:"nid"`
	Person
	at time.Time
}

type sender interface{ Send(line []byte) error }

// Helper answers the watch.
type Helper struct {
	link    sender
	session *dbus.Conn
	store   *Store

	callTimeout, sentTimeout, poll time.Duration

	mu      sync.Mutex
	texts   map[string]*result // nil while in progress
	order   []string
	started []time.Time
	replies []canReply

	connected    bool
	watchVersion string
	lastText     string
	logs         chan string // the watch's answer to a request for its log
}

func NewHelper(link sender, session *dbus.Conn, store *Store) *Helper {
	return &Helper{link: link, session: session, store: store, texts: map[string]*result{}, logs: make(chan string, 1),
		callTimeout: 20 * time.Second, sentTimeout: 40 * time.Second, poll: 500 * time.Millisecond}
}

// CanReply tells the watch that a notification is a text it may answer.
func (h *Helper) CanReply(notification uint32, from Person) {
	c := canReply{"can", notification, from, time.Now()}
	h.mu.Lock()
	h.replies = append(h.replies, c)
	if len(h.replies) > keepReplies {
		h.replies = h.replies[1:]
	}
	h.mu.Unlock()
	h.send(c)
}

// Ready repeats recent texts, because Amazfish delivers missed ones after a reconnection.
func (h *Helper) Ready() {
	h.mu.Lock()
	h.connected = true
	replies := append([]canReply(nil), h.replies...)
	h.mu.Unlock()
	for _, c := range replies {
		if time.Since(c.at) < repliesExpire {
			h.send(c)
		}
	}
}

func (h *Helper) Gone() {
	h.mu.Lock()
	h.connected, h.watchVersion = false, ""
	h.mu.Unlock()
}

func (h *Helper) State() (connected bool, watchVersion, lastText string) {
	h.mu.Lock()
	defer h.mu.Unlock()
	return h.connected, h.watchVersion, h.lastText
}

// OfferUpdate lets the watch tell its wearer. It downloads its own update.
func (h *Helper) OfferUpdate(version string) {
	h.send(map[string]string{"t": "update", "v": version})
}

func (h *Helper) WatchLog(wait time.Duration) string {
	select {
	case <-h.logs: // a late answer to an earlier request
	default:
	}
	if err := h.link.Send([]byte(`{"t":"log"}`)); err != nil {
		return "The watch is not connected"
	}
	select {
	case text := <-h.logs:
		return text
	case <-time.After(wait):
		return "The watch did not answer"
	}
}

func (h *Helper) Handle(line []byte) {
	var r request
	if err := json.Unmarshal(line, &r); err != nil {
		log.Print("The watch sent something unreadable")
		return
	}
	switch r.Type {
	case "people":
		answer := people{Type: "people", Query: r.Query, List: []Person{}}
		list, err := h.store.People(r.Query)
		if err != nil {
			log.Print("Reading contacts: ", err)
			answer.Why = "The phone's contacts can't be read"
		} else if list != nil {
			answer.List = list
		}
		h.send(answer)
	case "send":
		h.text(r)
	case "hello":
		h.mu.Lock()
		h.watchVersion = r.Version
		h.mu.Unlock()
	case "log":
		select {
		case h.logs <- r.Text:
		default:
		}
	}
}

func (h *Helper) text(r request) {
	if r.ID == "" {
		return
	}
	// The watch may repeat a request after losing the link. Never send twice.
	h.mu.Lock()
	previous, repeated := h.texts[r.ID]
	if !repeated {
		h.texts[r.ID] = nil
		h.order = append(h.order, r.ID)
		if len(h.order) > 200 {
			delete(h.texts, h.order[0])
			h.order = h.order[1:]
		}
	}
	h.mu.Unlock()
	if repeated {
		if previous != nil {
			h.send(*previous)
		}
		return
	}

	answer := result{Type: "sent", ID: r.ID}
	answer.State, answer.Why = h.deliver(r)
	log.Print("Text: ", answer.State, " ", answer.Why)
	h.mu.Lock()
	if answer.State == failed {
		delete(h.texts, r.ID) // it did not go out, so trying again is safe
	} else {
		h.texts[r.ID] = &answer
	}
	h.lastText = strings.TrimSpace(time.Now().Format("15:04 ") + answer.State + " " + answer.Why)
	h.mu.Unlock()
	h.send(answer)
}

func (h *Helper) deliver(r request) (state, why string) {
	to := clean(r.To)
	switch {
	case !isNumber(to):
		return failed, "That isn't a phone number"
	case strings.TrimSpace(r.Text) == "":
		return failed, "The message is empty"
	case utf8.RuneCountInString(r.Text) > maxText:
		return failed, "The message is too long"
	case !h.allowed():
		return failed, "Too many texts at once. Wait a few minutes"
	}
	account := r.Account
	if !isPhoneAccount(account) {
		if account = h.account(); account == "" {
			return failed, "No SIM account found on the phone"
		}
	}

	last, historyErr := h.store.LastEvent()
	ctx, cancel := context.WithTimeout(context.Background(), h.callTimeout)
	defer cancel()
	err := h.session.Object(messages, "/").CallWithContext(ctx, messages+".sendMessage", 0, account, to, r.Text).Err
	if err != nil {
		log.Print("Messages app: ", errorName(err))
		if neverStarted(err) {
			return failed, "The phone's Messages app didn't accept it (" + shortName(err) + ")"
		}
		return unknown, "The phone's Messages app didn't answer (" + shortName(err) + ")"
	}
	if historyErr != nil {
		log.Print("Reading history: ", historyErr)
		return passed, ""
	}
	for end := time.Now().Add(h.sentTimeout); time.Now().Before(end); time.Sleep(h.poll) {
		status, found, err := h.store.SentStatus(last, to, r.Text)
		if err != nil {
			log.Print("Reading history: ", err)
			return passed, ""
		}
		if found && (status == statusSent || status == statusDelivered) {
			return sent, ""
		}
		if found && status >= statusFirstFailed {
			return failed, fmt.Sprintf("The network didn't take it (code %d)", status)
		}
	}
	return passed, ""
}

func (h *Helper) allowed() bool {
	h.mu.Lock()
	defer h.mu.Unlock()
	for len(h.started) > 0 && time.Since(h.started[0]) > limitWindow {
		h.started = h.started[1:]
	}
	if len(h.started) >= maxPerWindow {
		return false
	}
	h.started = append(h.started, time.Now())
	return true
}

// account picks the SIM of the latest chat, or else the first one the phone lists.
func (h *Helper) account() string {
	if a := h.store.lastAccount(); a != "" {
		return a
	}
	v, err := h.session.Object("org.freedesktop.Telepathy.AccountManager", "/org/freedesktop/Telepathy/AccountManager").
		GetProperty("org.freedesktop.Telepathy.AccountManager.ValidAccounts")
	if err != nil {
		return ""
	}
	paths, _ := v.Value().([]dbus.ObjectPath)
	for _, p := range paths {
		if isPhoneAccount(string(p)) {
			return string(p)
		}
	}
	return ""
}

func (h *Helper) send(message any) {
	line, err := json.Marshal(message)
	if err == nil {
		err = h.link.Send(line)
	}
	if err != nil && !errors.Is(err, errNoWatch) {
		log.Print("Writing to the watch: ", errorName(err))
	}
}

// neverStarted is true for errors that prove Messages did not act on the call.
func neverStarted(err error) bool {
	switch errorName(err) {
	case "org.freedesktop.DBus.Error.ServiceUnknown", "org.freedesktop.DBus.Error.UnknownMethod",
		"org.freedesktop.DBus.Error.UnknownObject", "org.freedesktop.DBus.Error.UnknownInterface",
		"org.freedesktop.DBus.Error.AccessDenied", "org.freedesktop.DBus.Error.InvalidArgs",
		"org.freedesktop.DBus.Error.NameHasNoOwner":
		return true
	}
	return false
}

// errorName leaves out D-Bus error details, which may quote the message.
func errorName(err error) string {
	var e dbus.Error
	if errors.As(err, &e) {
		return e.Name
	}
	return err.Error()
}

func shortName(err error) string {
	name := errorName(err)
	return name[strings.LastIndex(name, ".")+1:]
}
