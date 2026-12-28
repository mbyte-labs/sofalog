package common

import (
	"crypto/rand"
	"encoding/hex"
	"fmt"
	"slices"
	"strings"
	"unicode/utf8"

	"mbyte.ro/sofalog/httpx"
)

// Custom lists (D-048): the shapes and the rules three features share — lists
// (the web's routes), devicesync (the command batch) and restore (the
// backup-file importer). One definition of what a list may be called and how
// it may be ordered, so the three cannot disagree.

const (
	CustomListNameMax        = 100
	CustomListDescriptionMax = 1000
	// A list's uid is the creating side's own: the server's for a list made on
	// the web, a linked device's for one made there.
	CustomListUIDMax = 64
)

// CustomListTargets is what a custom list holds: titles, like the watchlist —
// never a season or an episode.
var CustomListTargets = []string{"movie", "show"}

// CustomListOrders is what a list's items can be sorted on. "rating" is the
// user's OWN rating, unrated titles last; "custom" is the hand-made order.
var CustomListOrders = []string{"title", "rating", "added", "custom"}

// CustomListParams is the body of POST and PUT /video/custom-lists: everything
// a user says about a list. An update states all four — an empty description
// clears it.
type CustomListParams struct {
	Name        string `json:"name"`
	Description string `json:"description"`
	OrderBy     string `json:"order_by"` // title | rating | added | custom
	Order       string `json:"order"`    // asc | desc
	// UID is set only by the device command batch (D-040), which creates a
	// list under the id the phone already knows it by. Never read from a
	// request body.
	UID string `json:"-"`
}

// CustomListItemParams is the body of POST /video/custom-lists/{id}/items: a
// tracking call's own. Position is the device command batch's — the place the
// phone gave the item — and is never read from a request body; without it the
// item goes last.
type CustomListItemParams struct {
	TrackParams
	Position *int `json:"-"`
}

// CustomList is a list as the API states it. ID is the local id every
// /video/custom-lists route takes.
type CustomList struct {
	ID          int64  `json:"id"`
	Name        string `json:"name"`
	Description string `json:"description"` // "" when the list has none
	OrderBy     string `json:"order_by"`    // title | rating | added | custom
	Order       string `json:"order"`       // asc | desc
	CreatedAt   string `json:"created_at"`  // RFC3339 UTC
}

// CustomListFromRow projects a stored list.
func CustomListFromRow(r CustomListRow) CustomList {
	return CustomList{ID: r.ID, Name: r.Name, Description: r.Description, OrderBy: r.OrderBy, Order: r.OrderDir, CreatedAt: r.CreatedAt}
}

// NormaliseCustomList trims a list's name and description and checks all four
// fields, returning the two strings as they are stored. The limits count
// characters, not bytes.
func NormaliseCustomList(p CustomListParams) (CustomListParams, error) {
	p.Name = strings.TrimSpace(p.Name)
	p.Description = strings.TrimSpace(p.Description)
	switch {
	case p.Name == "":
		return p, fmt.Errorf("%w: name is required", httpx.ErrValidation)
	case utf8.RuneCountInString(p.Name) > CustomListNameMax:
		return p, fmt.Errorf("%w: name is at most %d characters", httpx.ErrValidation, CustomListNameMax)
	case utf8.RuneCountInString(p.Description) > CustomListDescriptionMax:
		return p, fmt.Errorf("%w: description is at most %d characters", httpx.ErrValidation, CustomListDescriptionMax)
	case !slices.Contains(CustomListOrders, p.OrderBy):
		return p, fmt.Errorf("%w: order_by must be one of %s", httpx.ErrValidation, strings.Join(CustomListOrders, ", "))
	case p.Order != "asc" && p.Order != "desc":
		return p, fmt.Errorf("%w: order must be asc or desc", httpx.ErrValidation)
	}
	return p, nil
}

// ValidCustomListUID reports whether uid can name a list on the wire.
func ValidCustomListUID(uid string) bool {
	return uid != "" && len(uid) <= CustomListUIDMax
}

// NewCustomListUID makes the uid of a list created on the web: 128 random
// bits, in hex. A linked device makes its own (a UUID); the two never need to
// look alike, only to differ.
func NewCustomListUID() (string, error) {
	var b [16]byte
	if _, err := rand.Read(b[:]); err != nil {
		return "", err
	}
	return hex.EncodeToString(b[:]), nil
}
