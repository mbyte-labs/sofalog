package imdb

import (
	"net/http"
	"net/http/httptest"
	"testing"

	"mbyte.ro/sofalog/features/video/videotest"
)

func TestGetIMDbStatus(t *testing.T) {
	t.Parallel()
	for _, tc := range []struct {
		key  string
		want string
	}{
		{"key", `{"enabled":true}`},
		{"", `{"enabled":false}`},
	} {
		svc, _ := imdbService(t, tc.key, &videotest.ProviderStub{})
		mux := http.NewServeMux()
		NewHandler(svc).RegisterRoutes(mux)

		rec := httptest.NewRecorder()
		mux.ServeHTTP(rec, httptest.NewRequest("GET", "/api/v1/video/imdb-status", nil))
		if rec.Code != http.StatusOK {
			t.Fatalf("key %q: status = %d: %s", tc.key, rec.Code, rec.Body)
		}
		if rec.Body.String() != tc.want+"\n" {
			t.Errorf("key %q: body = %s, want %s", tc.key, rec.Body, tc.want)
		}
	}
}
