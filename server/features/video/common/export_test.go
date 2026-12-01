package common

// UpsertEpisodes exposes the one episode writer to this package's external
// tests, which drive it directly so a failure points at the SQL.
var UpsertEpisodes = upsertEpisodes
