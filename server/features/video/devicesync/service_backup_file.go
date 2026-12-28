package devicesync

import (
	"context"

	"mbyte.ro/sofalog/features/video/common"
)

// BackupFile is the user's video state as the backup file (D-043): the
// snapshot's title groups and custom lists under the file's envelope, the very document the
// Android app writes (domain/Backup.kt), so a file from either side restores on
// the other. It carries no revision — the app's strict reader refuses a field
// it does not define — and no appVersion, which names the app's build.
type BackupFile struct {
	Format        string               `json:"format"`
	SchemaVersion int                  `json:"schemaVersion"`
	ExportedAt    string               `json:"exportedAt"`
	Movies        []common.BackupMovie `json:"movies"`
	Shows         []common.BackupShow  `json:"shows"`
	Lists         []common.BackupList  `json:"lists"`
}

// BackupFile builds the user's backup file and the name it is saved under,
// stamped with the user's own day (D-038), as the app names its files. A pure
// local read: it never calls a provider.
func (s *Service) BackupFile(ctx context.Context, userID int64) (BackupFile, string, error) {
	clock, err := s.ClockFor(ctx, userID)
	if err != nil {
		return BackupFile{}, "", err
	}
	movies, shows, lists, err := s.titleGroups(ctx, userID)
	if err != nil {
		return BackupFile{}, "", err
	}
	file := BackupFile{
		Format:        common.BackupFormat,
		SchemaVersion: common.BackupSchemaVersion,
		ExportedAt:    clock.Now,
		Movies:        movies,
		Shows:         shows,
		Lists:         lists,
	}
	return file, "sofalog-backup-" + clock.Today + ".json", nil
}
