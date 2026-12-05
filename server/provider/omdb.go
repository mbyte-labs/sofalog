package provider

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"time"

	"mbyte.ro/sofalog/httpx"
)

const (
	// omdbBaseURL is OMDb's one endpoint; everything is a query on it.
	omdbBaseURL = "https://www.omdbapi.com/"

	// omdbInterval paces calls. OMDb's budget is per day, not per second —
	// 1,000 requests on the free key — so this only keeps a burst of page
	// views from arriving at once.
	omdbInterval = 100 * time.Millisecond

	// omdbTimeout bounds one call. A user's page is waiting on the answer,
	// though never blocked by it: the score loads beside the page.
	omdbTimeout = 10 * time.Second

	// omdbMaxBody caps one answer. A title document is a few kilobytes.
	omdbMaxBody = 1 << 20
)

// ErrOMDbAuth reports that OMDb refused the key. It deliberately does not wrap
// httpx.ErrProviderUnavailable: a wrong or unactivated key is the operator's
// configuration, not an outage — the ErrJellyfinAuth posture.
var ErrOMDbAuth = errors.New("omdb rejected the api key")

// OMDb answers one question: a title's IMDb score (D-042). It is not a
// metadata provider — nothing it returns becomes catalog data beyond that
// score and its vote count, which the video feature caches.
//
// Safe for concurrent use. The zero value is not usable; construct with
// NewOMDb.
type OMDb struct {
	apiKey string
	http   Doer
	limit  *limiter
}

// OMDbOption customises a client. It exists for tests — production passes none.
type OMDbOption func(*OMDb)

// WithOMDbHTTPDoer replaces the HTTP client. Tests inject a stub.
func WithOMDbHTTPDoer(d Doer) OMDbOption {
	return func(c *OMDb) { c.http = d }
}

// NewOMDb builds a client authenticating with apiKey. An empty key means "not
// configured": Configured reports false and every call fails without a
// request, so the video feature can hold a client unconditionally.
func NewOMDb(apiKey string, opts ...OMDbOption) *OMDb {
	c := &OMDb{
		apiKey: apiKey,
		http:   &http.Client{Timeout: omdbTimeout},
		limit:  newLimiter(omdbInterval),
	}
	for _, opt := range opts {
		opt(c)
	}
	return c
}

// Configured reports whether a key is set.
func (c *OMDb) Configured() bool {
	return c != nil && c.apiKey != ""
}

// APIKey returns the key itself, or "" when none is set. It exists for ONE
// caller: GET /video/sync/omdb-key, which a linked Android app asks only once
// its user chose the server's key (D-040) — the single route that hands a key
// to a client, and one that answers a device token only. Nothing else may read it — never a log line, never an error,
// never any other response.
func (c *OMDb) APIKey() string {
	if c == nil {
		return ""
	}
	return c.apiKey
}

// OMDbRating is IMDb's score for one title. Both are nil when IMDb has none —
// OMDb says "N/A" for an unreleased or barely-voted title.
type OMDbRating struct {
	Rating *float64
	Votes  *int64
}

// omdbBody is the part of OMDb's answer this client reads. OMDb reports most
// failures in the body rather than the status.
type omdbBody struct {
	Response   string `json:"Response"`
	Error      string `json:"Error"`
	IMDBRating string `json:"imdbRating"`
	IMDBVotes  string `json:"imdbVotes"`
}

// Rating looks one title up by its IMDb id. With season and episode both
// positive, imdbID is a SHOW's id and the answer is that episode's score —
// OMDb resolves the pair itself, by IMDb's numbering.
//
// The key rides in the query (OMDb offers no header form), so every error
// built here names no URL and passes through redact.
//
// Mapping: a refused key is ErrOMDbAuth; a title OMDb does not know is
// httpx.ErrNotFound; a spent daily limit, any other failure and any transport
// error are an outage.
func (c *OMDb) Rating(ctx context.Context, imdbID string, season, episode int) (OMDbRating, error) {
	if !c.Configured() {
		return OMDbRating{}, fmt.Errorf("%w: no OMDb key configured — set OMDB_API_KEY", httpx.ErrProviderUnavailable)
	}
	if err := c.limit.wait(ctx); err != nil {
		return OMDbRating{}, fmt.Errorf("%w: omdb: %s", httpx.ErrProviderUnavailable, redact(err.Error()))
	}

	query := url.Values{"i": {imdbID}, "apikey": {c.apiKey}}
	if season > 0 && episode > 0 {
		query.Set("Season", strconv.Itoa(season))
		query.Set("Episode", strconv.Itoa(episode))
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, omdbBaseURL+"?"+query.Encode(), nil)
	if err != nil {
		return OMDbRating{}, fmt.Errorf("%w: omdb: %s", httpx.ErrProviderUnavailable, redact(err.Error()))
	}
	req.Header.Set("Accept", "application/json")

	resp, err := c.http.Do(req)
	if err != nil {
		return OMDbRating{}, fmt.Errorf("%w: omdb %s: %s", httpx.ErrProviderUnavailable, imdbID, redact(err.Error()))
	}
	defer resp.Body.Close()

	raw, err := io.ReadAll(io.LimitReader(resp.Body, omdbMaxBody))
	if err != nil {
		return OMDbRating{}, fmt.Errorf("%w: reading omdb %s response: %s", httpx.ErrProviderUnavailable, imdbID, redact(err.Error()))
	}
	var body omdbBody
	decoded := json.Unmarshal(raw, &body) == nil
	reason := strings.ToLower(body.Error)

	// A spent limit and a refused key are both a 401; only the text tells them
	// apart, so the text is read first.
	switch {
	case strings.Contains(reason, "limit"):
		return OMDbRating{}, fmt.Errorf("%w: omdb daily request limit reached", httpx.ErrProviderUnavailable)
	case strings.Contains(reason, "api key"), resp.StatusCode == http.StatusUnauthorized, resp.StatusCode == http.StatusForbidden:
		return OMDbRating{}, fmt.Errorf("%w (%d)", ErrOMDbAuth, resp.StatusCode)
	case resp.StatusCode < 200 || resp.StatusCode > 299:
		return OMDbRating{}, fmt.Errorf("%w: omdb %s returned %s", httpx.ErrProviderUnavailable, imdbID, resp.Status)
	case !decoded:
		return OMDbRating{}, fmt.Errorf("%w: omdb %s sent an unreadable answer", httpx.ErrProviderUnavailable, imdbID)
	case strings.EqualFold(body.Response, "True"):
		return OMDbRating{Rating: omdbScore(body.IMDBRating), Votes: omdbVotes(body.IMDBVotes)}, nil
	case strings.EqualFold(body.Response, "False"):
		return OMDbRating{}, fmt.Errorf("%w: omdb does not list %s", httpx.ErrNotFound, imdbID)
	}
	return OMDbRating{}, fmt.Errorf("%w: omdb %s sent an unexpected answer", httpx.ErrProviderUnavailable, imdbID)
}

// omdbScore parses "8.7"; "N/A", garbage and zero are nil.
func omdbScore(s string) *float64 {
	v, err := strconv.ParseFloat(strings.TrimSpace(s), 64)
	if err != nil || v <= 0 {
		return nil
	}
	return &v
}

// omdbVotes parses "2,134,567"; "N/A", garbage and zero are nil.
func omdbVotes(s string) *int64 {
	v, err := strconv.ParseInt(strings.ReplaceAll(strings.TrimSpace(s), ",", ""), 10, 64)
	if err != nil || v <= 0 {
		return nil
	}
	return &v
}
