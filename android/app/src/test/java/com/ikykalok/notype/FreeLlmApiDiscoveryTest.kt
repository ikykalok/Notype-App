package com.ikykalok.notype

import com.ikykalok.notype.network.ModelDiscoveryService
import com.ikykalok.notype.network.OpenAiCompatibleClient
import com.ikykalok.notype.network.ProviderUrlValidator
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class FreeLlmApiDiscoveryTest {

    private lateinit var server: MockWebServer

    @Before
    fun setup() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun teardown() {
        server.shutdown()
    }

    @Test
    fun pinsAutoRoutersExcludesFusionAndFiltersNonChatModels() {
        val raw = listOf(
            "fusion",
            "auto",
            "auto:fast",
            "auto:custom-tier",
            "llama-3.3-70b-versatile",
            "text-embedding-3-large",
            "whisper-large-v3",
            "dall-e-3",
            "playai-tts"
        )
        val organized = ModelDiscoveryService.organizeModels(
            rawModelIds = raw,
            isFreeLlmApi = true,
            showAllModels = false
        )

        assertTrue("auto" in organized.routerModels)
        assertTrue("auto:fast" in organized.routerModels)
        assertTrue("auto:smart" in organized.routerModels)
        assertTrue("auto:reliable" in organized.routerModels)
        assertTrue("auto:balanced" in organized.routerModels)
        assertTrue("auto:cheap" in organized.routerModels)
        assertTrue("auto:custom-tier" in organized.routerModels)
        assertFalse("fusion" in organized.routerModels)
        assertFalse("fusion" in organized.chatModels)

        assertEquals(listOf("llama-3.3-70b-versatile"), organized.chatModels)
        assertEquals(listOf("whisper-large-v3"), organized.sttModels)
    }

    @Test
    fun fetchesAvailableModelsFirstAndFallsBackToPlainModels() = runTest {
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"data":[{"id":"auto:fast"},{"id":"qwen/qwen3.8-27b"},{"id":"fusion"}]}""")
        )

        val client = OpenAiCompatibleClient()
        val baseUrl = server.url("/v1").toString().trimEnd('/')
        val models = client.fetchModels(baseUrl, apiKey = "test-key", isFreeLlmApi = true)

        assertEquals(listOf("auto:fast", "qwen/qwen3.8-27b", "fusion"), models)
        val firstReq = server.takeRequest()
        val secondReq = server.takeRequest()
        assertTrue(firstReq.path!!.endsWith("/v1/models?available=true"))
        assertTrue(secondReq.path!!.endsWith("/v1/models"))
        assertEquals("Bearer test-key", secondReq.getHeader("Authorization"))
    }

    @Test
    fun validatorAllowsLocalAndLanHttpWhileBlockingPublicHttp() {
        assertTrue(ProviderUrlValidator.normalizePreservingPath("http://127.0.0.1:31415/v1").isValid)
        assertTrue(ProviderUrlValidator.normalizePreservingPath("http://localhost:11434/v1").isValid)
        assertTrue(ProviderUrlValidator.normalizePreservingPath("http://192.168.1.42:31415/v1").isValid)
        assertTrue(ProviderUrlValidator.normalizePreservingPath("https://api.groq.com/openai/v1/").isValid)

        val publicHttp = ProviderUrlValidator.normalizePreservingPath("http://api.example.com/v1")
        assertFalse(publicHttp.isValid)
    }
}
