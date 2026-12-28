package ro.mbyte.sofalog.domain

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ro.mbyte.sofalog.data.CopyKind
import java.io.File
import java.time.Instant

/**
 * The shared backup-restore cases (SPEC D-040): the server imports this same file for a linked
 * device and runs them against its Go reader and validator (`backup_fixtures_test.go` in
 * `video/restore`), so the two cannot drift. `files` is which documents are a backup at all;
 * `validate` is which entries of one are skipped — kind, type and reason, in order — and which
 * title groups remain, each with the number of entries it carries.
 */
class BackupRestoreFixturesTest {
    @Serializable
    private data class SkipCase(val kind: String, val type: String, val reason: String)

    @Serializable
    private data class GroupCase(val tmdbId: Long, val entries: Int)

    @Serializable
    private data class FileCase(val name: String, val file: JsonElement, val refused: String? = null)

    @Serializable
    private data class ValidateCase(
        val name: String,
        val backup: JsonElement,
        val skips: List<SkipCase>,
        /** The ids of the planned custom lists (D-048), in order; absent means none. */
        val lists: List<String> = emptyList(),
        val movies: List<GroupCase>,
        val shows: List<GroupCase>,
    )

    @Serializable
    private data class RestoreFile(
        val now: String,
        @SerialName("copy_kinds") val copyKinds: List<String>,
        val files: List<FileCase>,
        val validate: List<ValidateCase>,
    )

    private fun parse(body: JsonElement) = parseSofalogBackup { body.toString().byteInputStream() }

    @Test
    fun sharedFixtures() {
        val source = File("../../fixtures/video-rules/backup-restore.json")
        assertTrue("fixture not found at ${source.absolutePath}", source.exists())
        val file = Json.decodeFromString<RestoreFile>(source.readText())
        val now = Instant.parse(file.now)
        assertTrue(file.files.isNotEmpty() && file.validate.isNotEmpty())
        // The fixture's kinds are the kinds: one added on a single side would otherwise pass here
        // and be refused by the other reader.
        assertEquals(file.copyKinds, CopyKind.entries.map { it.value })

        for (c in file.files) {
            val refused = (parse(c.file) as? BackupParse.Rejected)?.code
            assertEquals(c.name, c.refused, refused)
        }
        for (c in file.validate) {
            val backup = (parse(c.backup) as BackupParse.Ok).backup
            val (plan, skips) = validateSofalogBackup(backup, now, file.copyKinds.toSet())
            assertEquals(c.name, c.skips, skips.map { SkipCase(it.kind, it.type.orEmpty(), it.reason) })
            assertEquals(c.name, c.lists, plan.lists.map { it.id })
            assertEquals(c.name, c.movies, plan.movies.map { GroupCase(it.tmdbId, it.entries) })
            assertEquals(c.name, c.shows, plan.shows.map { GroupCase(it.tmdbId, it.entries) })
        }
    }
}
