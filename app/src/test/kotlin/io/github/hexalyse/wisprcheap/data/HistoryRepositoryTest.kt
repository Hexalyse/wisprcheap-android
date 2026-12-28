package io.github.hexalyse.wisprcheap.data

import io.github.hexalyse.wisprcheap.core.history.HistoryEntry
import io.github.hexalyse.wisprcheap.core.history.HistoryJson
import io.github.hexalyse.wisprcheap.core.history.Period
import io.github.hexalyse.wisprcheap.core.history.Timestamps
import io.github.hexalyse.wisprcheap.core.history.TranscriptionInfo
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import java.io.File
import java.nio.file.Files
import java.time.Duration
import java.time.Instant
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HistoryRepositoryTest {
    private val dir = Files.createTempDirectory("wisprcheap-repository-test").toFile()
    private val file = File(dir, "history.jsonl")
    private val deletedOnServer = mutableListOf<HistoryEntry>()
    private val deletedAudio = mutableListOf<String>()
    private var enabled = true

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively()
    }

    private fun entry(id: String, daysAgo: Long, audio: String? = null) = HistoryEntry(
        ts = Timestamps.iso(Instant.now() - Duration.ofDays(daysAgo)),
        id = id,
        device = "dev_phone",
        transcription = TranscriptionInfo("elevenlabs", "scribe_v3"),
        text = id,
        words = 1,
        audioFile = audio,
    )

    private fun TestScope.repository() = HistoryRepository(
        file, backgroundScope, { enabled }, { "dev_phone" }, { deletedOnServer += it }, { deletedAudio += it },
    )

    @Test
    fun startsWithTheRecentEntriesAndLoadsTheRestOnDemand() = runTest {
        val old = entry("old", daysAgo = 90)
        val recent = entry("recent", daysAgo = 1)
        file.writeText(listOf(old, recent).joinToString("") { HistoryJson.encodeLine(it) + "\n" })
        val history = repository()
        assertEquals(HistoryView(listOf(recent), older = 1, loaded = true), history.view.first { it.loaded })
        assertEquals(setOf("old", "recent"), history.ids())
        assertEquals(2, history.byMonth().sumOf { it.dictations })
        assertEquals(listOf(1, 1, 2), listOf(Period.WEEK, Period.DAYS_30, Period.ALL).map { history.stats(it, ownOnly = true).summary.dictations })
        assertEquals(0, history.changes.value, "reading the file must not start a sync")

        history.loadOlder()
        assertEquals(HistoryView(listOf(old, recent), older = 0, loaded = true), history.view.value)
    }

    @Test
    fun anEntryAddedDuringTheStartupIsKept() = runTest {
        file.writeText(HistoryJson.encodeLine(entry("a", daysAgo = 1)) + "\n")
        val history = repository()
        history.add(entry("b", daysAgo = 0).copy(device = null))
        assertEquals(listOf("a", "b"), history.view.first { it.entries.size == 2 }.entries.map { it.id })
        assertEquals("dev_phone", history.view.value.entries.last().device)
        assertEquals(2, file.readLines().size)
    }

    @Test
    fun deletingAlsoDeletesTheAudioAndTheServerCopy() = runTest {
        val failed = entry("failed", daysAgo = 0, audio = "/recordings/failed.wav")
        val history = repository()
        history.add(failed)
        enabled = false
        val session = entry("session", daysAgo = 0)
        history.add(session)
        history.delete(session)
        assertTrue(deletedOnServer.isEmpty(), "never sent to the server")
        history.delete(failed)
        assertEquals(listOf(failed), deletedOnServer)
        assertEquals(listOf("/recordings/failed.wav"), deletedAudio)
        assertEquals("", file.readText())
    }
}
