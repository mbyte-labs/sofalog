package common

import (
	"context"
	"encoding/json"

	"mbyte.ro/sofalog/db"
	"mbyte.ro/sofalog/provider"
)

// BackfillEpisodeTMDBIDs fills episodes.tmdb_id for rows written before the
// column existed (D-040), out of the season documents already stored — a pure
// local pass, never a provider call. It returns how many rows it filled.
//
// There is no "done" marker: the rows themselves say what is left, so a pass
// cut short by a restart simply resumes, and one that has nothing to do costs
// one query. It runs once at startup, before the background loops; from then
// on upsertEpisodes writes the id with every season it stores.
//
// One transaction per season, so a large library never holds the writer for
// long. A document that does not decode is skipped — its rows keep NULL and
// are filled by that season's next refresh.
func (s *Core) BackfillEpisodeTMDBIDs(ctx context.Context) (int, error) {
	docs, err := seasonsMissingEpisodeTMDBIDs(ctx, s.DB)
	if err != nil {
		return 0, err
	}
	filled := 0
	for _, doc := range docs {
		if err := ctx.Err(); err != nil {
			return filled, err
		}
		var snap struct {
			Episodes []provider.TMDBTVSeasonEpisode `json:"episodes"`
		}
		if json.Unmarshal([]byte(doc.MetadataJSON), &snap) != nil {
			continue
		}
		n := 0
		err := s.DB.InTx(ctx, func(tx db.Tx) error {
			n = 0
			for _, e := range snap.Episodes {
				if e.ID <= 0 {
					continue
				}
				ok, err := backfillEpisodeTMDBID(ctx, tx, doc.ShowID, doc.SeasonNumber, e.EpisodeNumber, e.ID)
				if err != nil {
					return err
				}
				if ok {
					n++
				}
			}
			return nil
		})
		if err != nil {
			return filled, err
		}
		filled += n
	}
	return filled, nil
}
