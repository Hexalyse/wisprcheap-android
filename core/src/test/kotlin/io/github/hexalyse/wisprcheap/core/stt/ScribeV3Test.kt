package io.github.hexalyse.wisprcheap.core.stt

import io.github.hexalyse.wisprcheap.core.pipeline.Harness
import io.github.hexalyse.wisprcheap.core.pipeline.Harness.Companion.formFields
import io.github.hexalyse.wisprcheap.core.settings.DictionaryEntry
import io.github.hexalyse.wisprcheap.core.settings.ElevenLabsSettings
import io.github.hexalyse.wisprcheap.core.settings.NumbersFormat
import io.github.hexalyse.wisprcheap.core.settings.Settings
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Scribe v3 request parameters (desktop `transcribe.rs` tests). */
class ScribeV3Test {
    private val h = Harness()

    @AfterTest
    fun close() = h.close()

    private fun fields(
        language: String,
        override: String? = null,
        dictionary: List<DictionaryEntry> = emptyList(),
        el: (ElevenLabsSettings) -> ElevenLabsSettings,
    ): List<Pair<String, String>> {
        val settings = h.settings { s ->
            s.copy(transcription = s.transcription.copy(language = language, elevenlabs = el(s.transcription.elevenlabs)))
        }
        h.stt("ok")
        val text = runBlocking { Transcriber.create(settings, h.keys, dictionary, h.http).transcribe(ShortArray(160), override) }
        assertEquals("ok", text)
        return formFields(h.take())
    }

    private fun List<Pair<String, String>>.values(name: String) = filter { it.first == name }.map { it.second }

    @Test
    fun sendsNumbersFormatAndSecondaryLanguagesWithoutThePrimary() {
        val f = fields("fr", dictionary = listOf(DictionaryEntry("WisprCheap"))) {
            it.copy(noVerbatim = true, secondaryLanguages = listOf("en", "fr"))
        }
        assertEquals(listOf("scribe_v3"), f.values("model_id"))
        assertEquals(listOf("fr"), f.values("language_code"))
        assertEquals(listOf("digits"), f.values("numbers_format"))
        assertEquals(listOf("en"), f.values("secondary_language_codes"))
        assertEquals(listOf("WisprCheap"), f.values("keyterms"))
        assertEquals(listOf("true"), f.values("no_verbatim"))
    }

    @Test
    fun autoLanguageOmitsSecondaryLanguagesAndAutoNumbersOmitsTheParameter() {
        val el = { e: ElevenLabsSettings -> e.copy(numbersFormat = NumbersFormat.AUTO, secondaryLanguages = listOf("en", "fr")) }
        val f = fields("auto", el = el)
        assertTrue(f.values("language_code").isEmpty())
        assertTrue(f.values("numbers_format").isEmpty())
        // ElevenLabs returns HTTP 500 for secondary_language_codes without language_code.
        assertTrue(f.values("secondary_language_codes").isEmpty())

        // A translation pair's source language enables them, and is itself filtered out.
        val g = fields("auto", override = "en", el = el)
        assertEquals(listOf("en"), g.values("language_code"))
        assertEquals(listOf("fr"), g.values("secondary_language_codes"))
    }

    @Test
    fun wordsFormatAndCanonicalPrimaryFiltering() {
        val f = fields("fra") { it.copy(numbersFormat = NumbersFormat.WORDS, secondaryLanguages = listOf("fr", "de")) }
        assertEquals(listOf("words"), f.values("numbers_format"))
        assertEquals(listOf("de"), f.values("secondary_language_codes"))
    }

    @Test
    fun olderScribeModelsNeverGetV3OnlyParameters() {
        val logs = mutableListOf<String>()
        val settings = Settings().let {
            it.copy(transcription = it.transcription.copy(elevenlabs = it.transcription.elevenlabs.copy(model = "scribe_v2", secondaryLanguages = listOf("en"))))
        }
        Transcriber.create(settings, h.keys, emptyList(), h.http) { logs += it }
        assertTrue(logs.any { "only supported by Scribe v3" in it }, logs.toString())

        val f = fields("fr") { it.copy(model = "scribe_v2", numbersFormat = NumbersFormat.WORDS, secondaryLanguages = listOf("en")) }
        assertEquals(listOf("scribe_v2"), f.values("model_id"))
        assertTrue(f.values("numbers_format").isEmpty())
        assertTrue(f.values("secondary_language_codes").isEmpty())
    }
}
