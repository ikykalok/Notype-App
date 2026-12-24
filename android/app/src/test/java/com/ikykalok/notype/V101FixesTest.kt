package com.ikykalok.notype

import com.ikykalok.notype.data.ProviderPreset
import com.ikykalok.notype.network.ApiAutoDetector
import com.ikykalok.notype.network.OpenAiCompatibleClient
import com.ikykalok.notype.offline.OfflineModelCatalog
import com.ikykalok.notype.offline.OfflineModelManager
import com.ikykalok.notype.service.TypingFocusDebouncer
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.io.path.createTempDirectory

class V101FixesTest {

    @Test
    fun apiAutoDetector_identifiesPrefixesAndFreeLlmApi() {
        assertEquals(ProviderPreset.GROQ, ApiAutoDetector.detectCandidates("gsk_test123").first())
        assertEquals(ProviderPreset.OPENROUTER, ApiAutoDetector.detectCandidates("sk-or-v1-abc").first())
        assertEquals(ProviderPreset.ANTHROPIC, ApiAutoDetector.detectCandidates("sk-ant-api03-abc").first())
        assertEquals(ProviderPreset.GEMINI, ApiAutoDetector.detectCandidates("AIzaSyTestKey").first())
        assertEquals(ProviderPreset.OPENAI, ApiAutoDetector.detectCandidates("sk-proj-xyz").first())
        assertEquals(
            ProviderPreset.FREE_LLM_API,
            ApiAutoDetector.detectCandidates("", "http://127.0.0.1:31415/v1").first()
        )
    }

    @Test
    fun apiAutoDetector_verifiesValidKeyAndRejectsFake401Key() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            // 1. Valid server returning models
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""{"data":[{"id":"whisper-large-v3-turbo"},{"id":"llama-3.3-70b-versatile"}]}""")
            )
            val base = server.url("/v1").toString().removeSuffix("/")
            val ok = ApiAutoDetector.detectAndVerify(
                client = OpenAiCompatibleClient(),
                rawKey = "gsk_valid_key",
                customBaseUrl = base
            )
            assertTrue(ok.success)
            assertEquals("whisper-large-v3-turbo", ok.selectedSttModel)

            // 2. Fake key rejected with 401
            server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":"invalid_api_key"}"""))
            val bad = ApiAutoDetector.detectAndVerify(
                client = OpenAiCompatibleClient(),
                rawKey = "gsk_fake_key",
                customBaseUrl = base
            )
            assertFalse(bad.success)
            assertTrue(bad.message.contains("Invalid API key", ignoreCase = true))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun offlineDownloader_followsRedirectsAndValidatesGgmlMagic() = runBlocking {
        val server = MockWebServer()
        server.start()
        val tmpDir = createTempDirectory("notype_dl_test").toFile()
        try {
            val payload = ByteArray(5000) { 0 }.also {
                "lmgg".toByteArray().copyInto(it, 0)
            }
            server.enqueue(MockResponse().setResponseCode(302).addHeader("Location", "/cdn/model.bin"))
            server.enqueue(MockResponse().setResponseCode(200).setBody(okio.Buffer().write(payload)))

            val mgr = OfflineModelManager(tmpDir)
            val spec = OfflineModelCatalog.entries.first().copy(
                downloadUrl = server.url("/resolve/main/ggml-tiny.en-q5_1.bin?download=true").toString()
            )
            val downloaded = mgr.downloadModel(spec)
            assertTrue(downloaded.isFile)
            assertTrue(OfflineModelManager.validateGgmlFile(downloaded))
        } finally {
            tmpDir.deleteRecursively()
            server.shutdown()
        }
    }

    @Test
    fun cloudWhisperLanguageSanitizer_neverSendsLiteralAutoOrHinglish() {
        assertNull(OpenAiCompatibleClient.normalizeCloudWhisperLanguage(""))
        assertNull(OpenAiCompatibleClient.normalizeCloudWhisperLanguage("auto"))
        assertNull(OpenAiCompatibleClient.normalizeCloudWhisperLanguage("Auto-detect"))
        assertNull(OpenAiCompatibleClient.normalizeCloudWhisperLanguage("hinglish"))
        assertEquals("hi", OpenAiCompatibleClient.normalizeCloudWhisperLanguage("hi-IN"))
        assertEquals("en", OpenAiCompatibleClient.normalizeCloudWhisperLanguage("en-US"))
    }

    @Test
    fun typingFocusDebouncer_showsImmediatelyAndHidesAfterDebounce() {
        val debouncer = TypingFocusDebouncer(debounceHideMs = 400L)
        assertFalse(debouncer.evaluate(false, 0L))
        assertTrue(debouncer.evaluate(true, 100L))
        // Still visible during <400ms flicker
        assertTrue(debouncer.evaluate(false, 250L))
        // Recovers if typing focus returns
        assertTrue(debouncer.evaluate(true, 350L))
        // Hides after >=400ms without typing focus
        assertTrue(debouncer.evaluate(false, 500L))
        assertFalse(debouncer.evaluate(false, 950L))
    }
}
