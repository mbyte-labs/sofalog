package provider

import (
	"context"
	"errors"
	"fmt"
	"io"
	"net/http"
	"strings"
	"testing"

	"mbyte.ro/sofalog/httpx"
)

// omdbStub answers every request with one scripted status and body, recording
// the requests. No test reaches the network.
type omdbStub struct {
	requests []*http.Request
	status   int
	body     string
	err      error
}

func (s *omdbStub) Do(req *http.Request) (*http.Response, error) {
	s.requests = append(s.requests, req)
	if s.err != nil {
		return nil, s.err
	}
	status := s.status
	if status == 0 {
		status = http.StatusOK
	}
	return &http.Response{
		StatusCode: status,
		Status:     fmt.Sprintf("%d %s", status, http.StatusText(status)),
		Body:       io.NopCloser(strings.NewReader(s.body)),
		Header:     make(http.Header),
	}, nil
}

func TestOMDbRating(t *testing.T) {
	t.Parallel()

	t.Run("a rated title", func(t *testing.T) {
		t.Parallel()
		stub := &omdbStub{body: `{"Title":"The Matrix","imdbRating":"8.7","imdbVotes":"2,134,567","Response":"True"}`}
		got, err := NewOMDb("secret", WithOMDbHTTPDoer(stub)).Rating(context.Background(), "tt0133093", 0, 0)
		if err != nil {
			t.Fatalf("Rating: %v", err)
		}
		if got.Rating == nil || *got.Rating != 8.7 || got.Votes == nil || *got.Votes != 2134567 {
			t.Errorf("got %+v, want 8.7 / 2134567", got)
		}
		q := stub.requests[0].URL.Query()
		if q.Get("i") != "tt0133093" || q.Get("apikey") != "secret" || q.Has("Season") || q.Has("Episode") {
			t.Errorf("query = %v", q)
		}
	})

	t.Run("an episode is addressed by the show's id and its position", func(t *testing.T) {
		t.Parallel()
		stub := &omdbStub{body: `{"imdbRating":"9.1","imdbVotes":"30,001","Response":"True"}`}
		if _, err := NewOMDb("secret", WithOMDbHTTPDoer(stub)).Rating(context.Background(), "tt0903747", 2, 5); err != nil {
			t.Fatalf("Rating: %v", err)
		}
		q := stub.requests[0].URL.Query()
		if q.Get("i") != "tt0903747" || q.Get("Season") != "2" || q.Get("Episode") != "5" {
			t.Errorf("query = %v", q)
		}
	})

	t.Run("N/A is no score, not an error", func(t *testing.T) {
		t.Parallel()
		stub := &omdbStub{body: `{"imdbRating":"N/A","imdbVotes":"N/A","Response":"True"}`}
		got, err := NewOMDb("secret", WithOMDbHTTPDoer(stub)).Rating(context.Background(), "tt1", 0, 0)
		if err != nil || got.Rating != nil || got.Votes != nil {
			t.Errorf("got %+v, %v; want nils and no error", got, err)
		}
	})

	failures := []struct {
		name   string
		status int
		body   string
		err    error
		want   error
	}{
		{"a refused key", 401, `{"Response":"False","Error":"Invalid API key!"}`, nil, ErrOMDbAuth},
		{"a bare 401", 401, ``, nil, ErrOMDbAuth},
		{"a spent daily limit is an outage, not a bad key", 401, `{"Response":"False","Error":"Request limit reached!"}`, nil, httpx.ErrProviderUnavailable},
		{"an unknown id", 200, `{"Response":"False","Error":"Incorrect IMDb ID."}`, nil, httpx.ErrNotFound},
		{"an unknown episode", 200, `{"Response":"False","Error":"Series or episode not found!"}`, nil, httpx.ErrNotFound},
		{"a server error", 503, `<html>down</html>`, nil, httpx.ErrProviderUnavailable},
		{"an unreadable answer", 200, `not json`, nil, httpx.ErrProviderUnavailable},
		{"a transport error", 0, ``, errors.New(`Get "https://www.omdbapi.com/?apikey=secret&i=tt1": timeout`), httpx.ErrProviderUnavailable},
	}
	for _, tt := range failures {
		t.Run(tt.name, func(t *testing.T) {
			t.Parallel()
			stub := &omdbStub{status: tt.status, body: tt.body, err: tt.err}
			_, err := NewOMDb("secret", WithOMDbHTTPDoer(stub)).Rating(context.Background(), "tt1", 0, 0)
			if !errors.Is(err, tt.want) {
				t.Fatalf("err = %v, want %v", err, tt.want)
			}
			if strings.Contains(err.Error(), "secret") {
				t.Errorf("the key leaked into the error: %v", err)
			}
		})
	}

	t.Run("unconfigured sends nothing", func(t *testing.T) {
		t.Parallel()
		stub := &omdbStub{}
		c := NewOMDb("", WithOMDbHTTPDoer(stub))
		if c.Configured() {
			t.Error("Configured() = true with no key")
		}
		if _, err := c.Rating(context.Background(), "tt1", 0, 0); !errors.Is(err, httpx.ErrProviderUnavailable) {
			t.Errorf("err = %v, want ErrProviderUnavailable", err)
		}
		if len(stub.requests) != 0 {
			t.Errorf("%d requests sent, want none", len(stub.requests))
		}
	})
}
