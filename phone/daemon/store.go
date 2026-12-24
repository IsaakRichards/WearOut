package main

import (
	"database/sql"
	"errors"
	"os"
	"strings"

	_ "github.com/mattn/go-sqlite3"
)

// Codes from libcommhistory's event.h.
const (
	typeSMS, typeMMS  = 2, 6
	outbound          = 2
	statusSent        = 2
	statusDelivered   = 3
	statusFirstFailed = 4
)

const (
	maxRecent = 15
	maxPeople = 30
	maxFound  = 20
)

// Store reads Sailfish's own databases. It never writes to them.
type Store struct {
	History  string
	Contacts []string // the first one that exists is used
}

type contact struct {
	name, number string
	favorite     bool
}

func open(path string) (*sql.DB, error) {
	if _, err := os.Stat(path); err != nil {
		return nil, err
	}
	return sql.Open("sqlite3", "file:"+path+"?mode=ro&_busy_timeout=2000")
}

func (s *Store) contacts() ([]contact, error) {
	err := errors.New("no contacts database")
	for _, path := range s.Contacts {
		var db *sql.DB
		if db, err = open(path); err != nil {
			continue
		}
		defer db.Close()
		// Collection 1 holds the merged contacts shown in the People app; flag 4 marks deleted ones.
		var rows *sql.Rows
		rows, err = db.Query(`
			SELECT D.displayLabel, P.phoneNumber, COALESCE(F.isFavorite, 0)
			FROM Contacts C
			JOIN PhoneNumbers P ON P.contactId = C.contactId
			JOIN DisplayLabels D ON D.contactId = C.contactId
			LEFT JOIN Favorites F ON F.contactId = C.contactId
			WHERE C.collectionId = 1 AND C.isDeactivated = 0 AND C.changeFlags < 4
				AND P.phoneNumber IS NOT NULL AND D.displayLabel IS NOT NULL
			ORDER BY D.displayLabel COLLATE NOCASE`)
		if err != nil {
			return nil, err
		}
		defer rows.Close()
		var all []contact
		for rows.Next() {
			var c contact
			if err := rows.Scan(&c.name, &c.number, &c.favorite); err != nil {
				return nil, err
			}
			if c.number = clean(c.number); isNumber(c.number) {
				all = append(all, c)
			}
		}
		return all, rows.Err()
	}
	return nil, err
}

func (s *Store) recent() ([]Person, error) {
	db, err := open(s.History)
	if err != nil {
		return nil, err
	}
	defer db.Close()
	rows, err := db.Query(`
		SELECT G.remoteUids, G.localUid FROM Groups G
		JOIN Events E ON E.groupId = G.id
		WHERE E.type IN (?, ?) AND G.remoteUids IS NOT NULL AND G.localUid IS NOT NULL
		GROUP BY G.id ORDER BY MAX(E.endTime) DESC LIMIT 60`, typeSMS, typeMMS)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var all []Person
	for rows.Next() && len(all) < maxRecent {
		var p Person
		if err := rows.Scan(&p.To, &p.Account); err != nil {
			return nil, err
		}
		if isPhoneAccount(p.Account) && isNumber(p.To) { // group chats list several numbers
			p.Name = p.To
			all = append(all, p)
		}
	}
	return all, rows.Err()
}

// People lists recent chats, then favourites. With a query it searches the contacts.
func (s *Store) People(query string) ([]Person, error) {
	contacts, contactsErr := s.contacts()
	if query = strings.ToLower(strings.TrimSpace(query)); query != "" {
		var found []Person
		digits := clean(query)
		for _, c := range contacts {
			if strings.Contains(strings.ToLower(c.name), query) || isNumber(digits) && strings.Contains(c.number, digits) {
				found = add(found, Person{Name: c.name, To: c.number}, maxFound)
			}
		}
		return found, contactsErr
	}

	recent, recentErr := s.recent()
	var people []Person
	for _, p := range recent {
		for _, c := range contacts {
			if sameNumber(c.number, p.To) {
				p.Name = c.name
				break
			}
		}
		people = add(people, p, maxPeople)
	}
	for _, c := range contacts {
		if c.favorite {
			people = add(people, Person{Name: c.name, To: c.number}, maxPeople)
		}
	}
	if len(people) == 0 {
		return nil, errors.Join(contactsErr, recentErr)
	}
	return people, nil
}

func add(list []Person, p Person, limit int) []Person {
	for _, other := range list {
		if sameNumber(other.To, p.To) {
			return list
		}
	}
	if len(list) >= limit {
		return list
	}
	return append(list, p)
}

// LastEvent marks where the history ends before a text is sent.
func (s *Store) LastEvent() (int64, error) {
	db, err := open(s.History)
	if err != nil {
		return 0, err
	}
	defer db.Close()
	var id int64
	err = db.QueryRow(`SELECT COALESCE(MAX(id), 0) FROM Events`).Scan(&id)
	return id, err
}

// SentStatus finds a text sent after the given event. found is false until Messages records it.
func (s *Store) SentStatus(after int64, to, text string) (status int, found bool, err error) {
	db, err := open(s.History)
	if err != nil {
		return 0, false, err
	}
	defer db.Close()
	rows, err := db.Query(`SELECT remoteUid, status FROM Events
		WHERE id > ? AND direction = ? AND freeText = ? ORDER BY id DESC`, after, outbound, text)
	if err != nil {
		return 0, false, err
	}
	defer rows.Close()
	for rows.Next() {
		var remote sql.NullString
		if err := rows.Scan(&remote, &status); err != nil {
			return 0, false, err
		}
		if sameNumber(remote.String, to) {
			return status, true, nil
		}
	}
	return 0, false, rows.Err()
}

func (s *Store) lastAccount() string {
	if recent, err := s.recent(); err == nil && len(recent) > 0 {
		return recent[0].Account
	}
	return ""
}

func isPhoneAccount(account string) bool {
	return strings.HasPrefix(account, "/org/freedesktop/Telepathy/Account/ring/")
}

// clean drops the punctuation people write in phone numbers.
func clean(number string) string {
	return strings.Map(func(r rune) rune {
		if strings.ContainsRune(" -().\u00a0", r) {
			return -1
		}
		return r
	}, number)
}

func isNumber(s string) bool {
	digits := strings.TrimPrefix(s, "+")
	if len(digits) < 3 || len(digits) > 20 {
		return false
	}
	for _, r := range digits {
		if r < '0' || r > '9' {
			return false
		}
	}
	return true
}

// sameNumber treats +1 850 555 0100 and 850 555 0100 as equal.
func sameNumber(a, b string) bool {
	a, b = strings.TrimPrefix(clean(a), "+"), strings.TrimPrefix(clean(b), "+")
	if a == b {
		return true
	}
	n := min(len(a), len(b), 10)
	return n >= 7 && a[len(a)-n:] == b[len(b)-n:]
}
