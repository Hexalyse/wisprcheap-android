package io.github.hexalyse.wisprcheap.core.history

import io.github.hexalyse.wisprcheap.core.sync.legacyEntryId
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HistoryRetentionTest {
    private fun entry(id: String, ts: String, text: String) = HistoryEntry(
        ts = ts,
        id = id,
        durationSec = 1.5,
        transcription = TranscriptionInfo("elevenlabs", "scribe_v2", 100, 0),
        raw = text,
        text = text,
        words = text.split(" ").size,
        costUsd = Costs(0.001, null, 0.001),
    )

    private val dir = Files.createTempDirectory("wisprcheap-history-test").toFile()
    private val file = File(dir, "history.jsonl")

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively()
    }

    private fun archive(since: String = "") = HistoryArchive(file).also { it.load(since) }

    private val first = entry("11111111-1111-4111-8111-111111111111", "2026-08-01T10:00:00.000Z", "the first one")
    private val second = entry("22222222-2222-4222-8222-222222222222", "2026-10-01T10:05:00.000Z", "persisted two")
    private val remote = entry("44444444-4444-4444-8444-444444444444", "2026-10-01T10:02:00.000Z", "from laptop").copy(device = "dev_laptop")

    @Test
    fun sessionOnlyEntriesAreNeverStoredNorSynced() {
        val sessionOnly = entry("33333333-3333-4333-8333-333333333333", "2026-10-01T10:10:00.000Z", "private session dictation")
        val a = archive()
        a.add(first, persist = true)
        a.add(second, persist = true)
        // The user turns "Keep a history" off and dictates: shown for this session only.
        a.add(sessionOnly, persist = false)
        assertEquals(listOf(first, second, sessionOnly), a.entries)

        // Whatever rewrites or reads the file must leave it out.
        assertEquals(1, a.addAll(listOf(remote), persist = true))
        assertEquals(true, a.delete(first))
        a.load("")
        assertEquals(listOf(remote, second, sessionOnly), a.entries)
        assertEquals(setOf(remote.id, second.id), a.ids().toSet<String?>())
        assertEquals(listOf(second), a.own("dev_phone", emptySet()))
        assertEquals(listOf(remote, second), archive().entries)

        assertEquals(false, a.delete(sessionOnly))
        assertNull(a.delete(sessionOnly))
    }

    @Test
    fun olderEntriesStayInTheFile() {
        archive().run { listOf(first, second).forEach { add(it, persist = true) } }
        val a = archive(since = "2026-09-01T00:00:00.000Z")
        assertEquals(listOf(second) to 1, a.entries to a.older)

        // Merging an old entry of another device keeps the order of the file.
        val older = entry("55555555-5555-4555-8555-555555555555", "2026-07-01T10:00:00.000Z", "old laptop entry")
        assertEquals(2, a.addAll(listOf(remote, older), persist = true))
        assertEquals(0, a.addAll(listOf(older, first), persist = true))
        assertEquals(listOf(remote, second) to 2, a.entries to a.older)
        assertEquals(true, a.delete(second))
        assertEquals(listOf(older, first, remote), archive().entries)

        // Statistics, sync and export still see everything.
        assertEquals(listOf("2026-10", "2026-08", "2026-07"), a.byMonth(ZoneOffset.UTC).map { it.label })
        val today = LocalDate.parse("2026-10-03")
        fun words(period: Period, include: (HistoryEntry) -> Boolean = { true }) = a.stats(period, today, ZoneOffset.UTC, include).summary.words
        assertEquals(older.words + first.words + remote.words, words(Period.ALL))
        assertEquals(older.words + first.words, words(Period.ALL) { it.device == null })
        assertEquals(remote.words, words(Period.WEEK))
        assertEquals(listOf(older, first), a.own("dev_phone", emptySet()))
        assertEquals(listOf(older), a.own("dev_phone", setOf(first.id!!)))
        val out = ByteArrayOutputStream()
        a.export(out)
        assertEquals(file.readText(), out.toString(Charsets.UTF_8))

        a.load("")
        assertEquals(listOf(older, first, remote) to 0, a.entries to a.older)
        assertEquals(listOf(older, first, remote), a.clear().persisted)
        assertEquals("", file.readText())
    }

    @Test
    fun entriesWithoutIdAndDamagedLines() {
        val legacy = first.copy(id = null)
        file.writeText(
            HistoryJson.encodeLine(legacy) + "\n{\"ts\":\"2026-09-0\n\n" +
                // Another field order, and a text that looks like a key.
                """{"device":"dev_x","text":"\"id\":","id":"abc","words":1,"ts":"2026-09-02T00:00:00.000Z","transcription":{"provider":"p","model":"m"}}""" + "\n",
        )
        val a = archive()
        assertEquals(listOf(null, "abc"), a.entries.map { it.id })
        assertEquals(setOf("abc"), a.ids().toSet<String>())
        assertEquals(listOf(legacy), a.own("dev_phone", emptySet()))
        assertTrue(a.own("dev_phone", setOf(legacyEntryId("dev_phone", legacy.ts))).isEmpty())
    }

    @Test
    fun theRecentPartCoversTheCurrentMonth() {
        assertEquals("2026-12-01T00:00:00.000Z", HistoryArchive.recentSince(Instant.parse("2026-12-31T23:00:00Z"), ZoneOffset.UTC))
        assertEquals("2026-11-10T12:00:00.000Z", HistoryArchive.recentSince(Instant.parse("2026-12-10T12:00:00Z"), ZoneOffset.UTC))
    }

    @Test
    fun ownedAudioPathsConfinesAccessToRecordingsDirectory() {
        val root = Files.createTempDirectory("wisprcheap-audio-test").toFile()
        try {
            val recordings = File(root, "recordings").apply { mkdirs() }
            val owned = File(recordings, "failed-2026-10-01.wav").apply { writeBytes(ByteArray(64)) }
            val outside = File(root, "settings.json").apply { writeText("{}") }
            val traversal = File(recordings, "../settings.json")

            assertNotNull(OwnedAudioPaths.resolve(recordings, owned.absolutePath))
            assertNull(OwnedAudioPaths.resolve(recordings, outside.absolutePath))
            assertNull(OwnedAudioPaths.resolve(recordings, traversal.path))
            assertNull(OwnedAudioPaths.resolve(recordings, recordings.absolutePath))
            assertNull(OwnedAudioPaths.resolve(recordings, "C:/Users/alice/recordings/failed.wav"))
            assertNull(OwnedAudioPaths.resolve(recordings, null))
            assertNull(OwnedAudioPaths.resolve(recordings, "  "))
        } finally {
            root.deleteRecursively()
        }
    }
}
