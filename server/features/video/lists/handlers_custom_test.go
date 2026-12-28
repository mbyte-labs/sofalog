package lists

import (
	"encoding/json"
	"fmt"
	"net/http"
	"testing"

	"mbyte.ro/sofalog/features/video/videotest"
)

// The custom-list routes end to end (D-048): one list's whole life.
func TestCustomListRoutes(t *testing.T) {
	t.Parallel()
	stub := &videotest.ProviderStub{Bodies: map[string]string{"/3/movie/603": videotest.MatrixDetailsBody}}
	mux, user := trackingTestMux(t, stub)
	do := func(method, path, body string, want int) map[string]any {
		t.Helper()
		rec := videotest.DoTracking(t, mux, user, method, "/api/v1/video/custom-lists"+path, body)
		if rec.Code != want {
			t.Fatalf("%s %s = %d, want %d: %s", method, path, rec.Code, want, rec.Body)
		}
		var out map[string]any
		_ = json.Unmarshal(rec.Body.Bytes(), &out)
		return out
	}

	if rec := videotest.DoTracking(t, mux, user, "GET", "/api/v1/video/custom-lists", ""); rec.Code != http.StatusOK || rec.Body.String() != "[]\n" {
		t.Fatalf("no lists = %d %q, want an empty array", rec.Code, rec.Body)
	}

	created := do("POST", "", `{"name":"Heists","description":"In order","order_by":"custom","order":"asc"}`, http.StatusCreated)
	if created["name"] != "Heists" || created["description"] != "In order" || created["order_by"] != "custom" || created["order"] != "asc" {
		t.Fatalf("created = %v", created)
	}
	if _, leaked := created["uid"]; leaked {
		t.Errorf("the device's id for the list is in the response: %v", created)
	}
	id := fmt.Sprint(int64(created["id"].(float64)))

	do("POST", "", `{"name":"","order_by":"title","order":"asc"}`, http.StatusUnprocessableEntity)
	do("POST", "", `{"name":"x","order_by":"title","order":"asc","uid":"mine"}`, http.StatusBadRequest)
	do("GET", "/nope", "", http.StatusUnprocessableEntity)
	do("GET", "/999", "", http.StatusNotFound)

	added := do("POST", "/"+id+"/items", `{"target_type":"movie","tmdb_id":603}`, http.StatusOK)
	if added["created"] != true || added["target_type"] != "movie" {
		t.Fatalf("added = %v", added)
	}
	movieID := fmt.Sprint(int64(added["target_id"].(float64)))
	do("POST", "/999/items", `{"target_type":"movie","tmdb_id":603}`, http.StatusNotFound)
	do("POST", "/"+id+"/items", `{"target_type":"episode","tmdb_id":603,"season":1,"episode":1}`, http.StatusUnprocessableEntity)

	one := do("GET", "/"+id, "", http.StatusOK)
	if one["movies"] != float64(1) || one["shows"] != float64(0) || one["contains"] != false {
		t.Errorf("the list = %v", one)
	}
	rec := videotest.DoTracking(t, mux, user, "GET", "/api/v1/video/custom-lists/"+id+"/items", "")
	entries := videotest.DecodeWatchlist(t, rec)
	if len(entries) != 1 || entries[0]["target_type"] != "movie" || entries[0]["movie"] == nil || entries[0]["show"] != nil {
		t.Fatalf("items = %s", rec.Body)
	}
	rec = videotest.DoTracking(t, mux, user, "GET", "/api/v1/video/custom-lists?target_type=movie&target_id="+movieID, "")
	if rec.Code != http.StatusOK || !json.Valid(rec.Body.Bytes()) {
		t.Fatalf("lists for a target = %d %s", rec.Code, rec.Body)
	}
	var lists []map[string]any
	_ = json.Unmarshal(rec.Body.Bytes(), &lists)
	if len(lists) != 1 || lists[0]["contains"] != true {
		t.Errorf("lists for the movie = %s", rec.Body)
	}

	do("PUT", "/"+id+"/order", `{"items":[{"target_type":"movie","target_id":`+movieID+`}]}`, http.StatusNoContent)
	do("PUT", "/"+id+"/order", `{"items":[{"target_type":"season","target_id":1}]}`, http.StatusUnprocessableEntity)

	renamed := do("PUT", "/"+id, `{"name":"Capers","description":"","order_by":"rating","order":"desc"}`, http.StatusOK)
	if renamed["name"] != "Capers" || renamed["description"] != "" || renamed["order_by"] != "rating" {
		t.Errorf("renamed = %v", renamed)
	}

	do("DELETE", "/"+id+"/items/movie/"+movieID, "", http.StatusNoContent)
	do("DELETE", "/"+id+"/items/movie/"+movieID, "", http.StatusNoContent)
	do("DELETE", "/"+id, "", http.StatusNoContent)
	do("DELETE", "/"+id, "", http.StatusNotFound)
}
