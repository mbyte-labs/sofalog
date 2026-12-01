package devicesync

import (
	"encoding/json"
	"os"
	"testing"
)

// The command wire shape is written by the Android app's outbox and read here.
// fixtures/video-rules/sync-commands.json holds one well-formed command of
// every type, and the envelopes this server refuses before running anything;
// the app's serializer runs the same file, so a field renamed on one side
// fails the other.
func TestCommandFixtures(t *testing.T) {
	raw, err := os.ReadFile("../../../../fixtures/video-rules/sync-commands.json")
	if err != nil {
		t.Fatalf("reading the fixture: %v", err)
	}
	var file struct {
		Cases []struct {
			Name    string          `json:"name"`
			Command json.RawMessage `json:"command"`
			// supported: the server knows the type. valid: its envelope is
			// well-formed, so it goes on to be located and written.
			Supported bool `json:"supported"`
			Valid     bool `json:"valid"`
		} `json:"cases"`
	}
	if err := json.Unmarshal(raw, &file); err != nil {
		t.Fatalf("decoding the fixture: %v", err)
	}
	if len(file.Cases) == 0 {
		t.Fatal("the fixture holds no cases")
	}

	covered := map[string]bool{}
	for _, tc := range file.Cases {
		t.Run(tc.Name, func(t *testing.T) {
			var c Command
			readable := json.Unmarshal(tc.Command, &c) == nil
			kind, supported := commandKinds[c.Type]
			if supported != tc.Supported {
				t.Fatalf("supported = %v, want %v (type %q)", supported, tc.Supported, c.Type)
			}
			if !supported {
				return
			}
			msg := ""
			if readable {
				msg = checkEnvelope(c, kind)
			}
			if valid := readable && msg == ""; valid != tc.Valid {
				t.Errorf("valid = %v, want %v (%s)", valid, tc.Valid, msg)
			}
			if tc.Valid {
				covered[c.Type] = true
			}
		})
	}
	// A type added to the server without a case here is a type the app's side
	// has nothing to be held to.
	for name := range commandKinds {
		if !covered[name] {
			t.Errorf("no well-formed %q command in the fixture", name)
		}
	}
}
