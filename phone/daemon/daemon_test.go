package main

import (
	"bufio"
	"crypto/sha256"
	"database/sql"
	"encoding/base64"
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"
	"unicode/utf16"

	"github.com/godbus/dbus/v5"
)

const account = "/org/freedesktop/Telepathy/Account/ring/tel/account0"

func startBus(t *testing.T) string {
	t.Helper()
	cmd := exec.Command("dbus-daemon", "--session", "--nofork", "--print-address")
	out, _ := cmd.StdoutPipe()
	if err := cmd.Start(); err != nil {
		t.Skip("no dbus-daemon: ", err)
	}
	t.Cleanup(func() { cmd.Process.Kill(); cmd.Wait() })
	address, _ := bufio.NewReader(out).ReadString('\n')
	return strings.TrimSpace(address)
}

func dial(t *testing.T, address string) *dbus.Conn {
	t.Helper()
	c, err := dbus.Connect(address)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { c.Close() })
	return c
}

func qtArg(s string) string {
	u := utf16.Encode([]rune(s))
	b := binary.BigEndian.AppendUint32(nil, 10)
	b = append(b, 0)
	b = binary.BigEndian.AppendUint32(b, uint32(2*len(u)))
	for _, x := range u {
		b = binary.BigEndian.AppendUint16(b, x)
	}
	return base64.StdEncoding.EncodeToString(b)
}

func testStore(t *testing.T) *Store {
	t.Helper()
	dir := t.TempDir()
	s := &Store{History: filepath.Join(dir, "h.db"), Contacts: []string{"/nonexistent", filepath.Join(dir, "c.db")}}
	run := func(path string, statements ...string) {
		db, err := sql.Open("sqlite3", path)
		if err != nil {
			t.Fatal(err)
		}
		defer db.Close()
		for _, q := range statements {
			if _, err := db.Exec(q); err != nil {
				t.Fatal(q, err)
			}
		}
	}
	run(s.History, `PRAGMA journal_mode = WAL`,
		`CREATE TABLE Groups (id INTEGER PRIMARY KEY, localUid TEXT, remoteUids TEXT, type INTEGER)`,
		`CREATE TABLE Events (id INTEGER PRIMARY KEY AUTOINCREMENT, type INTEGER, endTime INTEGER, direction INTEGER,
			status INTEGER, remoteUid TEXT, freeText TEXT, groupId INTEGER)`,
		`INSERT INTO Groups VALUES (1,'`+account+`','+18505550100',0),(2,'`+account+`','8505550111'||char(10)||'8505550122',0),
			(3,'`+account+`','8505550133',0),(4,'/org/freedesktop/Telepathy/Account/gabble/x','bob@example.org',0)`,
		`INSERT INTO Events (type,endTime,direction,groupId) VALUES (2,100,1,1),(2,300,1,2),(2,200,1,3),(1,400,1,4)`)
	run(s.Contacts[1], `PRAGMA journal_mode = WAL`,
		`CREATE TABLE Contacts (contactId INTEGER PRIMARY KEY, collectionId INTEGER, isDeactivated BOOL DEFAULT 0, changeFlags INTEGER DEFAULT 0)`,
		`CREATE TABLE PhoneNumbers (contactId INTEGER, phoneNumber TEXT)`,
		`CREATE TABLE DisplayLabels (contactId INTEGER, displayLabel TEXT)`,
		`CREATE TABLE Favorites (contactId INTEGER, isFavorite BOOL)`,
		`INSERT INTO Contacts VALUES (1,1,0,0),(2,2,0,0),(3,1,0,4),(4,1,0,0)`,
		`INSERT INTO PhoneNumbers VALUES (1,'(850) 555-0100'),(2,'(850) 555-0100'),(3,'8505550199'),(4,'850 555 0144')`,
		`INSERT INTO DisplayLabels VALUES (1,'Mom'),(2,'Mom copy'),(3,'Deleted'),(4,'Zoë')`,
		`INSERT INTO Favorites VALUES (4,1)`)
	return s
}

func TestPeople(t *testing.T) {
	s := testStore(t)
	got, err := s.People("")
	if err != nil {
		t.Fatal(err)
	}
	names := []string{}
	for _, p := range got {
		names = append(names, p.Name)
	}
	// Newest chat first, then names from contacts, then favourites. No group or chat accounts.
	if strings.Join(names, ",") != "8505550133,Mom,Zoë" {
		t.Error(names)
	}
	for query, want := range map[string]string{"zo": "Zoë", "0100": "Mom", "deleted": "", "%": ""} {
		found, err := s.People(query)
		if err != nil || len(found) > 1 || (len(found) == 1) != (want != "") || want != "" && found[0].Name != want {
			t.Error(query, found, err)
		}
	}
	if _, err := (&Store{History: "/no", Contacts: []string{"/no"}}).People(""); err == nil {
		t.Error("missing databases must be reported")
	}
}

func TestNumbers(t *testing.T) {
	if !sameNumber("+1 (850) 555-0100", "8505550100") || sameNumber("8505550100", "8505550101") || sameNumber("911", "5550911") {
		t.Error("sameNumber")
	}
	if isNumber("AMAZON") || isNumber("12") || !isNumber("72645") || isNumber("+1;850") {
		t.Error("isNumber")
	}
}

type capture struct {
	mu    sync.Mutex
	lines []string
}

func (c *capture) Send(line []byte) error {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.lines = append(c.lines, string(line))
	return nil
}

func (c *capture) last() (r result) {
	c.mu.Lock()
	defer c.mu.Unlock()
	if len(c.lines) > 0 {
		json.Unmarshal([]byte(c.lines[len(c.lines)-1]), &r)
	}
	return
}

// messagesApp stands in for Sailfish's Messages.
type messagesApp struct {
	mu     sync.Mutex
	calls  []string
	status int // recorded in the history; 0 records nothing
	db     string
}

func (m *messagesApp) SendMessage(account, to, text string) *dbus.Error {
	m.mu.Lock()
	defer m.mu.Unlock()
	m.calls = append(m.calls, to+"|"+text)
	if m.status != 0 {
		db, _ := sql.Open("sqlite3", m.db+"?_busy_timeout=2000")
		defer db.Close()
		db.Exec(`INSERT INTO Events (type,endTime,direction,status,remoteUid,freeText,groupId) VALUES (2,500,2,?,?,?,1)`, m.status, to, text)
	}
	return nil
}

func (m *messagesApp) sentTexts() []string {
	m.mu.Lock()
	defer m.mu.Unlock()
	return append([]string(nil), m.calls...)
}

func TestSending(t *testing.T) {
	address := startBus(t)
	store := testStore(t)
	out := &capture{}
	h := NewHelper(out, dial(t, address), store)
	h.sentTimeout, h.poll = 300*time.Millisecond, 20*time.Millisecond
	send := func(id, to, text string) result {
		line, _ := json.Marshal(request{Type: "send", ID: id, To: to, Account: account, Text: text})
		h.Handle(line)
		r := out.last()
		if r.ID != id {
			t.Fatal("no answer for ", id)
		}
		return r
	}

	if r := send("a", "8505550100", "hi"); r.State != failed {
		t.Error("without Messages: ", r)
	}

	app := &messagesApp{status: statusSent, db: store.History}
	phone := dial(t, address)
	phone.ExportWithMap(app, map[string]string{"SendMessage": "sendMessage"}, "/", messages)
	phone.RequestName(messages, 0)

	if r := send("a", "8505550100", "hi"); r.State != sent {
		t.Error("retry after a failure: ", r)
	}
	if r := send("a", "8505550100", "hi"); r.State != sent || len(app.sentTexts()) != 1 {
		t.Error("sent twice: ", r, app.sentTexts())
	}
	set := func(status int) { app.mu.Lock(); app.status = status; app.mu.Unlock() }
	set(5)
	if r := send("b", "+1 850 555 0100", "Zoë 👑 \"quoted\""); r.State != failed || app.sentTexts()[1] != "+18505550100|Zoë 👑 \"quoted\"" {
		t.Error(r, app.sentTexts())
	}
	set(0)
	if r := send("c", "8505550100", "quiet"); r.State != passed {
		t.Error(r)
	}
	for _, bad := range [][2]string{{"AMAZON", "x"}, {"8505550100", " "}, {"8505550100", strings.Repeat("x", maxText+1)}} {
		if r := send("bad"+bad[0]+bad[1][:1], bad[0], bad[1]); r.State != failed {
			t.Error(bad[0], r)
		}
	}
	for i := 0; i < maxPerWindow; i++ {
		h.allowed()
	}
	before := len(app.sentTexts())
	if r := send("d", "8505550100", "flood"); r.State != failed || len(app.sentTexts()) != before {
		t.Error("limit: ", r)
	}
}

type notifier struct{}

func (notifier) Notify(app string, replaces uint32, icon, summary, body string, actions []string, hints map[string]dbus.Variant, timeout int32) (uint32, *dbus.Error) {
	return 77, nil
}

func TestWatchTexts(t *testing.T) {
	address := startBus(t)
	t.Setenv("DBUS_SESSION_BUS_ADDRESS", address)
	server := dial(t, address)
	server.Export(notifier{}, "/org/freedesktop/Notifications", "org.freedesktop.Notifications")
	server.RequestName("org.freedesktop.Notifications", 0)

	type found struct {
		id   uint32
		from Person
	}
	got := make(chan found, 5)
	go WatchTexts(func(id uint32, from Person) { got <- found{id, from} })
	time.Sleep(300 * time.Millisecond)

	client := dial(t, address)
	notify := func(summary, to, method string) {
		hints := map[string]dbus.Variant{
			"x-nemo-remote-action-default": dbus.MakeVariant("org.sailfishos.Messages / org.sailfishos.Messages startConversation " + qtArg(account) + " " + qtArg(to) + " AAAAAQAA"),
			"x-nemo-remote-action-reply":   dbus.MakeVariant("org.sailfishos.Messages / org.sailfishos.Messages " + method + " " + qtArg(account) + " " + qtArg(to)),
			"urgency":                      dbus.MakeVariant(byte(1)),
		}
		if err := client.Object("org.freedesktop.Notifications", "/org/freedesktop/Notifications").Call(
			"org.freedesktop.Notifications.Notify", 0, "Messages", uint32(0), "", summary, "hello", []string{}, hints, int32(-1)).Err; err != nil {
			t.Fatal(err)
		}
	}
	notify("Bank", "BANKALERT", "sendMessage") // cannot be answered
	notify("Mail", "+18505550100", "somethingElse")
	notify("Mom", "+18505550100", "sendMessage")
	select {
	case f := <-got:
		if f.id != 77 || f.from != (Person{"Mom", "+18505550100", account}) {
			t.Error(f)
		}
	case <-time.After(3 * time.Second):
		t.Fatal("nothing seen")
	}
	if len(got) != 0 {
		t.Error("unexpected extra")
	}
}

// watch stands in for BlueZ with the watch app behind it.
type watch struct {
	mu       sync.Mutex
	received []byte
	started  int
}

func (w *watch) WriteValue(value []byte, options map[string]dbus.Variant) *dbus.Error {
	w.mu.Lock()
	defer w.mu.Unlock()
	w.received = append(w.received, value...)
	return nil
}
func (w *watch) StartNotify() *dbus.Error { w.mu.Lock(); w.started++; w.mu.Unlock(); return nil }

type manager struct {
	mu     sync.Mutex
	all    objects
	paired bool
}

func (m *manager) GetManagedObjects() (objects, *dbus.Error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	all := objects{}
	for path, interfaces := range m.all {
		all[path] = interfaces
	}
	all["/org/bluez/hci1/dev_A"] = map[string]map[string]dbus.Variant{
		ifaceDevice: {"Connected": dbus.MakeVariant(true), "Paired": dbus.MakeVariant(m.paired)},
	}
	return all, nil
}

func TestLink(t *testing.T) {
	address := startBus(t)
	server := dial(t, address)
	const dev, svc, in, out = "/org/bluez/hci1/dev_A", "/org/bluez/hci1/dev_A/s", "/org/bluez/hci1/dev_A/s/in", "/org/bluez/hci1/dev_A/s/out"
	v := dbus.MakeVariant
	m := &manager{all: objects{
		svc: {ifaceService: {"Device": v(dbus.ObjectPath(dev))}},
		in:  {ifaceChar: {"UUID": v(strings.ToUpper(uuidFromWatch)), "Service": v(dbus.ObjectPath(svc))}},
		out: {ifaceChar: {"UUID": v(uuidToWatch), "Service": v(dbus.ObjectPath(svc)), "MTU": v(uint16(50))}},
	}}
	w := &watch{}
	server.Export(m, "/", "org.freedesktop.DBus.ObjectManager")
	server.Export(w, in, ifaceChar)
	server.Export(w, out, ifaceChar)
	server.RequestName(bluez, 0)
	changed := func(path dbus.ObjectPath, iface string, p map[string]dbus.Variant) {
		server.Emit(path, propsChanged, iface, p, []string{})
	}

	ready, lines := make(chan bool, 5), make(chan string, 5)
	l := NewLink(dial(t, address))
	l.OnReady = func() { ready <- true }
	l.OnGone = func() {}
	l.OnLine = func(line []byte) { lines <- string(line) }
	go l.Run()

	select {
	case <-ready:
		t.Fatal("accepted a device that is not paired")
	case <-time.After(500 * time.Millisecond):
	}
	if l.Send([]byte("x")) != errNoWatch {
		t.Error("sent without a watch")
	}
	m.mu.Lock()
	m.paired = true
	m.mu.Unlock()
	changed(dev, ifaceDevice, map[string]dbus.Variant{"ServicesResolved": v(true)})
	select {
	case <-ready:
	case <-time.After(3 * time.Second):
		t.Fatal("never connected")
	}

	for _, part := range []string{"{\"t\":\"pe", "ople\"}\r\n{\"t\"", ":\"send\"}\r\n"} {
		changed(in, ifaceChar, map[string]dbus.Variant{"Value": v([]byte(part))})
	}
	got := map[string]bool{<-lines: true, <-lines: true}
	if !got[`{"t":"people"}`] || !got[`{"t":"send"}`] {
		t.Error(got)
	}

	long := strings.Repeat("0123456789", 30)
	var wait sync.WaitGroup
	for _, s := range []string{long, "short"} {
		wait.Add(1)
		go func() { defer wait.Done(); l.Send([]byte(s)) }()
	}
	wait.Wait()
	w.mu.Lock()
	written := string(w.received)
	w.mu.Unlock()
	if s := written; s != long+"\nshort\n" && s != "short\n"+long+"\n" {
		t.Error("messages were mixed: ", s)
	}

	changed(dev, ifaceDevice, map[string]dbus.Variant{"Connected": v(false)})
	time.Sleep(100 * time.Millisecond)
	if l.Send([]byte("x")) != errNoWatch {
		t.Error("still connected")
	}
	changed(dev, ifaceDevice, map[string]dbus.Variant{"Connected": v(true)})
	select {
	case <-ready:
	case <-time.After(3 * time.Second):
		t.Fatal("never reconnected")
	}
}

func TestUpdater(t *testing.T) {
	content := []byte(strings.Repeat("package", 50000))
	sum := sha256.Sum256(content)
	digest := "sha256:" + hex.EncodeToString(sum[:])
	tag := "v0.10.0"
	var server *httptest.Server
	server = httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/latest" {
			name := "harbour-wearout-" + strings.TrimPrefix(tag, "v") + "-1.aarch64.rpm"
			json.NewEncoder(w).Encode(map[string]any{"tag_name": tag, "assets": []map[string]any{
				{"name": "wearout-watch.apk", "size": 1},
				{"name": name, "size": len(content), "digest": digest, "browser_download_url": server.URL + "/files/" + name},
			}})
			return
		}
		w.Write(content)
	}))
	defer server.Close()
	u := NewUpdater("0.9.9", filepath.Join(t.TempDir(), "Downloads"))
	u.latestURL, u.filesURL = server.URL+"/latest", server.URL+"/files/"

	u.Download() // nothing found yet
	if u.State().Phase != "" {
		t.Error(u.State())
	}
	if v := u.Check(); v != "0.10.0" || u.State().Phase != "available" {
		t.Fatal(v, u.State())
	}
	u.Download()
	got, err := os.ReadFile(u.State().Path)
	if u.State().Phase != "ready" || err != nil || string(got) != string(content) {
		t.Fatal(u.State(), err)
	}

	digest = "sha256:" + strings.Repeat("0", 64)
	u.Check()
	u.Download()
	if s := u.State(); s.Phase != "failed" || s.Path != "" {
		t.Error("damaged package accepted: ", s)
	}
	if left, _ := filepath.Glob(filepath.Join(u.Dir, ".wearout*")); len(left) != 0 {
		t.Error("left behind ", left)
	}
	tag = "v0.9.9"
	if u.Check() != "" || u.State().Phase != "current" {
		t.Error(u.State())
	}
}

func TestNewer(t *testing.T) {
	for _, c := range []struct {
		a, b string
		want bool
	}{{"0.10.0", "0.9.9", true}, {"0.3.0", "0.3.0", false}, {"1.0.0", "0.9.0", true}, {"0.3.0", "dev", false}, {"x", "0.1.0", false}} {
		if newer(c.a, c.b) != c.want {
			t.Error(c)
		}
	}
}

func TestLogFile(t *testing.T) {
	l := &LogFile{Path: filepath.Join(t.TempDir(), "new/dir/log")}
	for _, s := range []string{"one\n", "two\n", "three\n"} {
		l.Write([]byte(s))
	}
	if got := l.Tail(2); got != "three\ntwo" {
		t.Error(got)
	}
}

func TestControl(t *testing.T) {
	address := startBus(t)
	store := testStore(t)
	out := &capture{}
	h := NewHelper(out, dial(t, address), store)
	c := &Control{helper: h, log: &LogFile{Path: filepath.Join(t.TempDir(), "log")}, updater: NewUpdater("0.3.0", t.TempDir()), system: dial(t, address)}
	if err := c.Serve(dial(t, address)); err != nil {
		t.Fatal(err)
	}
	h.Ready()
	h.Handle([]byte(`{"t":"hello","v":"0.3.0"}`))
	app := dial(t, address).Object(controlName, controlPath)
	var status string
	if err := app.Call(controlName+".status", 0).Store(&status); err != nil {
		t.Fatal(err)
	}
	var s struct {
		Watch        bool
		WatchVersion string
		Problems     []string
	}
	if json.Unmarshal([]byte(status), &s); !s.Watch || s.WatchVersion != "0.3.0" || len(s.Problems) != 0 {
		t.Error(status)
	}
	go func() {
		time.Sleep(100 * time.Millisecond)
		h.Handle([]byte(`{"t":"log","text":"watch says"}`))
	}()
	var text string
	if err := app.Call(controlName+".watchLog", 0).Store(&text); err != nil || text != "watch says" {
		t.Error(text, err)
	}
}
