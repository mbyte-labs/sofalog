package common_test

import (
	"context"
	"errors"
	"testing"

	"mbyte.ro/sofalog/db"
	"mbyte.ro/sofalog/features/video/common"
	"mbyte.ro/sofalog/features/video/videotest"
	"mbyte.ro/sofalog/httpx"
	"mbyte.ro/sofalog/provider"
)

func upsertSeason(t *testing.T, database *db.DB, showID int64, season int, eps []provider.TMDBTVSeasonEpisode) {
	t.Helper()
	err := database.InTx(context.Background(), func(tx db.Tx) error {
		return common.UpsertEpisodes(context.Background(), tx, showID, season, eps)
	})
	if err != nil {
		t.Fatalf("upserting season %d: %v", season, err)
	}
}

// episodeTMDBID reads the id one position holds; 0 stands for NULL.
func episodeTMDBID(t *testing.T, database *db.DB, showID int64, season, number int) int64 {
	t.Helper()
	row, err := common.GetEpisodeByShowKey(context.Background(), database, showID, season, number)
	if err != nil {
		t.Fatalf("reading S%dE%d: %v", season, number, err)
	}
	if row.TMDBID == nil {
		return 0
	}
	return *row.TMDBID
}

func ep(id int64, number int) provider.TMDBTVSeasonEpisode {
	return provider.TMDBTVSeasonEpisode{ID: id, EpisodeNumber: number, Name: "E"}
}

// The column is not unique (a UNIQUE would fail the refresh on a renumber), so
// "one row per id per show" is the writer's job. These cases are the renumbers
// TMDB actually performs.
func TestUpsertEpisodesTMDBID(t *testing.T) {
	t.Parallel()
	type pos struct{ season, number int }
	type write struct {
		season int
		eps    []provider.TMDBTVSeasonEpisode
	}
	tests := []struct {
		name   string
		writes []write
		want   map[pos]int64 // 0 = NULL
	}{
		{
			name:   "stores the id beside the position",
			writes: []write{{1, []provider.TMDBTVSeasonEpisode{ep(101, 1), ep(102, 2)}}},
			want:   map[pos]int64{{1, 1}: 101, {1, 2}: 102},
		},
		{
			name:   "a body with no id stores NULL",
			writes: []write{{1, []provider.TMDBTVSeasonEpisode{ep(0, 1)}}},
			want:   map[pos]int64{{1, 1}: 0},
		},
		{
			name: "a re-upsert replaces the id",
			writes: []write{
				{1, []provider.TMDBTVSeasonEpisode{ep(101, 1)}},
				{1, []provider.TMDBTVSeasonEpisode{ep(999, 1)}},
			},
			want: map[pos]int64{{1, 1}: 999},
		},
		{
			name: "a later body without an id keeps the known one",
			writes: []write{
				{1, []provider.TMDBTVSeasonEpisode{ep(101, 1)}},
				{1, []provider.TMDBTVSeasonEpisode{ep(0, 1)}},
			},
			want: map[pos]int64{{1, 1}: 101},
		},
		{
			// A two-parter merged: TMDB drops E2, E3 becomes E2. The old E3
			// row survives as a phantom and must give its id up.
			name: "an id that moved is released from its old position",
			writes: []write{
				{1, []provider.TMDBTVSeasonEpisode{ep(101, 1), ep(102, 2), ep(103, 3)}},
				{1, []provider.TMDBTVSeasonEpisode{ep(101, 1), ep(103, 2)}},
			},
			want: map[pos]int64{{1, 1}: 101, {1, 2}: 103, {1, 3}: 0},
		},
		{
			name: "two positions swapping ids converge in one pass",
			writes: []write{
				{1, []provider.TMDBTVSeasonEpisode{ep(101, 1), ep(102, 2)}},
				{1, []provider.TMDBTVSeasonEpisode{ep(102, 1), ep(101, 2)}},
			},
			want: map[pos]int64{{1, 1}: 102, {1, 2}: 101},
		},
		{
			// Top Gear's specials: the same episode re-filed under another
			// season, which arrives as that other season's document.
			name: "an id that moved to another season is released",
			writes: []write{
				{0, []provider.TMDBTVSeasonEpisode{ep(500, 1)}},
				{4, []provider.TMDBTVSeasonEpisode{ep(500, 1)}},
			},
			want: map[pos]int64{{0, 1}: 0, {4, 1}: 500},
		},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			t.Parallel()
			database := videotest.DB(t)
			show := videotest.SeedShow(t, database, 1396, "Breaking Bad")
			for _, w := range tt.writes {
				upsertSeason(t, database, show, w.season, w.eps)
			}
			for p, want := range tt.want {
				if got := episodeTMDBID(t, database, show, p.season, p.number); got != want {
					t.Errorf("S%dE%d tmdb_id = %d, want %d", p.season, p.number, got, want)
				}
			}
			dup := videotest.CountRows(t, database, `
SELECT COUNT(*) FROM (
    SELECT tmdb_id FROM episodes WHERE tmdb_id IS NOT NULL
    GROUP BY show_id, tmdb_id HAVING COUNT(*) > 1
) d`)
			if dup != 0 {
				t.Errorf("%d ids are held by more than one row of the show", dup)
			}
		})
	}
}

func TestUpsertEpisodesReleaseIsShowScoped(t *testing.T) {
	t.Parallel()
	database := videotest.DB(t)
	a := videotest.SeedShow(t, database, 1, "A")
	b := videotest.SeedShow(t, database, 2, "B")
	// TMDB's episode ids are global, so this cannot happen for real; the
	// release must still never reach into another show's rows.
	upsertSeason(t, database, a, 1, []provider.TMDBTVSeasonEpisode{ep(101, 1)})
	upsertSeason(t, database, b, 1, []provider.TMDBTVSeasonEpisode{ep(101, 2)})
	if got := episodeTMDBID(t, database, a, 1, 1); got != 101 {
		t.Errorf("show A lost its id: tmdb_id = %d, want 101", got)
	}
}

func TestGetEpisodeByShowTMDBID(t *testing.T) {
	t.Parallel()
	ctx := context.Background()
	database := videotest.DB(t)
	a := videotest.SeedShow(t, database, 1, "A")
	b := videotest.SeedShow(t, database, 2, "B")
	upsertSeason(t, database, a, 2, []provider.TMDBTVSeasonEpisode{ep(101, 5)})
	upsertSeason(t, database, b, 1, []provider.TMDBTVSeasonEpisode{ep(202, 1)})

	row, err := common.GetEpisodeByShowTMDBID(ctx, database, a, 101)
	if err != nil {
		t.Fatalf("resolving 101 in show A: %v", err)
	}
	if row.ShowID != a || row.SeasonNumber != 2 || row.EpisodeNumber != 5 {
		t.Errorf("resolved show %d S%dE%d, want show %d S2E5", row.ShowID, row.SeasonNumber, row.EpisodeNumber, a)
	}

	for name, tc := range map[string]struct{ show, id int64 }{
		"another show's id": {a, 202},
		"an unknown id":     {a, 999},
	} {
		if _, err := common.GetEpisodeByShowTMDBID(ctx, database, tc.show, tc.id); !errors.Is(err, httpx.ErrNotFound) {
			t.Errorf("%s: err = %v, want ErrNotFound", name, err)
		}
	}
}

func TestBackfillEpisodeTMDBIDs(t *testing.T) {
	t.Parallel()
	ctx := context.Background()
	const season1 = `{"episodes": [
		{"id": 101, "episode_number": 1},
		{"id": 102, "episode_number": 2},
		{"episode_number": 3}
	]}`

	t.Run("fills rows from the stored document and then has nothing to do", func(t *testing.T) {
		t.Parallel()
		database := videotest.DB(t)
		core := &common.Core{DB: database}
		show := videotest.SeedShow(t, database, 1396, "Breaking Bad")
		for n := 1; n <= 4; n++ { // E4 is a phantom the document no longer lists
			videotest.SeedEpisode(t, database, show, 1, n, nil)
		}
		videotest.SeedSeasonSnapshot(t, database, show, 1396, 1, nil, season1)

		n, err := core.BackfillEpisodeTMDBIDs(ctx)
		if err != nil || n != 2 {
			t.Fatalf("first pass = (%d, %v), want (2, nil)", n, err)
		}
		for number, want := range map[int]int64{1: 101, 2: 102, 3: 0, 4: 0} {
			if got := episodeTMDBID(t, database, show, 1, number); got != want {
				t.Errorf("S1E%d tmdb_id = %d, want %d", number, got, want)
			}
		}
		if n, err := core.BackfillEpisodeTMDBIDs(ctx); err != nil || n != 0 {
			t.Errorf("second pass = (%d, %v), want (0, nil)", n, err)
		}
	})

	t.Run("never overwrites an id the writer already stored", func(t *testing.T) {
		t.Parallel()
		database := videotest.DB(t)
		show := videotest.SeedShow(t, database, 1396, "Breaking Bad")
		// The live writer has a newer answer for E1 than the stored document.
		upsertSeason(t, database, show, 1, []provider.TMDBTVSeasonEpisode{ep(777, 1)})
		videotest.SeedEpisode(t, database, show, 1, 2, nil)
		videotest.SeedSeasonSnapshot(t, database, show, 1396, 1, nil, season1)

		if _, err := (&common.Core{DB: database}).BackfillEpisodeTMDBIDs(ctx); err != nil {
			t.Fatal(err)
		}
		if got := episodeTMDBID(t, database, show, 1, 1); got != 777 {
			t.Errorf("S1E1 tmdb_id = %d, want the writer's 777", got)
		}
		if got := episodeTMDBID(t, database, show, 1, 2); got != 102 {
			t.Errorf("S1E2 tmdb_id = %d, want 102", got)
		}
	})

	t.Run("does not hand out an id another row of the show holds", func(t *testing.T) {
		t.Parallel()
		database := videotest.DB(t)
		show := videotest.SeedShow(t, database, 1396, "Breaking Bad")
		// 101 already sits on S2E1; season 1's stale document still claims it.
		upsertSeason(t, database, show, 2, []provider.TMDBTVSeasonEpisode{ep(101, 1)})
		videotest.SeedEpisode(t, database, show, 1, 1, nil)
		videotest.SeedSeasonSnapshot(t, database, show, 1396, 1, nil, season1)

		if _, err := (&common.Core{DB: database}).BackfillEpisodeTMDBIDs(ctx); err != nil {
			t.Fatal(err)
		}
		if got := episodeTMDBID(t, database, show, 1, 1); got != 0 {
			t.Errorf("S1E1 tmdb_id = %d, want NULL", got)
		}
		if got := episodeTMDBID(t, database, show, 2, 1); got != 101 {
			t.Errorf("S2E1 tmdb_id = %d, want 101", got)
		}
	})

	t.Run("an undecodable document is skipped, the others still fill", func(t *testing.T) {
		t.Parallel()
		database := videotest.DB(t)
		show := videotest.SeedShow(t, database, 1396, "Breaking Bad")
		videotest.SeedEpisode(t, database, show, 1, 1, nil)
		videotest.SeedEpisode(t, database, show, 2, 1, nil)
		videotest.SeedSeasonSnapshot(t, database, show, 1396, 1, nil, `not json`)
		videotest.SeedSeasonSnapshot(t, database, show, 1396, 2, nil, `{"episodes": [{"id": 201, "episode_number": 1}]}`)

		n, err := (&common.Core{DB: database}).BackfillEpisodeTMDBIDs(ctx)
		if err != nil || n != 1 {
			t.Fatalf("pass = (%d, %v), want (1, nil)", n, err)
		}
		if got := episodeTMDBID(t, database, show, 2, 1); got != 201 {
			t.Errorf("S2E1 tmdb_id = %d, want 201", got)
		}
	})
}
