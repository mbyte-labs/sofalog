package details

import (
	"context"
	"strings"
	"testing"

	"mbyte.ro/sofalog/features/video/videotest"
	"mbyte.ro/sofalog/provider"
)

// The details views say whether IMDb scores are on (D-042) and, for an
// episode, hand over the owning show's IMDb id — the score itself is another
// route's, so none of these views ever waits on OMDb.
func TestIMDbFlags(t *testing.T) {
	t.Parallel()
	ctx := context.Background()
	showBody := strings.Replace(videotest.ShowWithSeasonBody, "{", `{"external_ids":{"imdb_id":"tt0903747"},`, 1)

	t.Run("off without a key", func(t *testing.T) {
		t.Parallel()
		svc, _ := detailsService(t, &videotest.ProviderStub{Bodies: map[string]string{
			"/3/movie/603": videotest.MatrixDetailsBody, "/3/tv/1396": showBody,
		}})
		userID := videotest.SeedUser(t, svc.DB, "alice")
		movie, err := svc.MovieDetails(ctx, userID, MovieDetailsParams{TMDBID: "603"})
		if err != nil {
			t.Fatalf("MovieDetails: %v", err)
		}
		if movie.IMDbRatings {
			t.Error("movie imdb_ratings = true with no key")
		}
		if _, err := svc.MaterialiseShow(ctx, 1396); err != nil {
			t.Fatalf("MaterialiseShow: %v", err)
		}
		ep, err := svc.EpisodeDetails(ctx, userID, EpisodeDetailsParams{TMDBID: "1396", Season: "1", Episode: "1"})
		if err != nil {
			t.Fatalf("EpisodeDetails: %v", err)
		}
		if ep.IMDbRatings || ep.ShowIMDBID != nil {
			t.Errorf("episode imdb_ratings = %v, show_imdb_id = %v; want false / null", ep.IMDbRatings, ep.ShowIMDBID)
		}
	})

	t.Run("on with a key: the flag, and a tracked show's id on its episodes", func(t *testing.T) {
		t.Parallel()
		svc, _ := detailsService(t, &videotest.ProviderStub{Bodies: map[string]string{
			"/3/movie/603": videotest.MatrixDetailsBody, "/3/tv/1396": showBody,
		}})
		svc.OMDb = provider.NewOMDb("key", provider.WithOMDbHTTPDoer(&videotest.ProviderStub{}))
		userID := videotest.SeedUser(t, svc.DB, "alice")

		movie, err := svc.MovieDetails(ctx, userID, MovieDetailsParams{TMDBID: "603"})
		if err != nil {
			t.Fatalf("MovieDetails: %v", err)
		}
		if !movie.IMDbRatings {
			t.Error("movie imdb_ratings = false with a key")
		}
		if _, err := svc.MaterialiseShow(ctx, 1396); err != nil {
			t.Fatalf("MaterialiseShow: %v", err)
		}
		show, err := svc.ShowDetails(ctx, userID, ShowDetailsParams{TMDBID: "1396"})
		if err != nil {
			t.Fatalf("ShowDetails: %v", err)
		}
		if !show.IMDbRatings {
			t.Error("show imdb_ratings = false with a key")
		}
		ep, err := svc.EpisodeDetails(ctx, userID, EpisodeDetailsParams{TMDBID: "1396", Season: "1", Episode: "1"})
		if err != nil {
			t.Fatalf("EpisodeDetails: %v", err)
		}
		if !ep.IMDbRatings || ep.ShowIMDBID == nil || *ep.ShowIMDBID != "tt0903747" {
			t.Errorf("episode imdb_ratings = %v, show_imdb_id = %v; want true / tt0903747", ep.IMDbRatings, ep.ShowIMDBID)
		}
	})
}
