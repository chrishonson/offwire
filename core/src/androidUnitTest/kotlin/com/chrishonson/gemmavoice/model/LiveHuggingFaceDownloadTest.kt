package com.chrishonson.gemmavoice.model

import com.chrishonson.gemmavoice.net.NetworkActivity
import com.chrishonson.gemmavoice.net.NetworkClient
import com.chrishonson.gemmavoice.net.isAuthorizedHuggingFaceUrl
import com.chrishonson.gemmavoice.net.isHuggingFaceHost
import com.chrishonson.gemmavoice.security.InMemoryHfTokenStore
import com.chrishonson.gemmavoice.security.SecretToken
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assume
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

private const val PUBLIC_REDIRECT_URL =
    "https://huggingface.co/openai-community/gpt2/resolve/main/model.safetensors"
private const val MEDGEMMA_MODEL_API_URL =
    "https://huggingface.co/api/models/litert-community/medgemma-2-e4b-it-litert-lm"
private const val SAMPLE_BYTE_COUNT = 16

class LiveHuggingFaceDownloadTest {
    private var tempDir: File? = null

    @BeforeTest
    fun setUp() {
        Assume.assumeTrue("Set HF_LIVE=1 to run live Hugging Face tests", System.getenv("HF_LIVE") == "1")
        tempDir = Files.createTempDirectory("live-hf-download-test").toFile()
    }

    @AfterTest
    fun tearDown() {
        tempDir?.deleteRecursively()
        tempDir = null
    }

    @Test
    fun publicResolveRedirectDropsAuthorizationOnCrossHostHop() {
        val hops = mutableListOf<Pair<URL, Boolean>>()
        val client = NetworkClient(NetworkActivity(now = { 0L })) { url ->
            val authorized = isAuthorizedHuggingFaceUrl(url)
            hops += url to authorized
            authorized
        }

        client.open(
            url = PUBLIC_REDIRECT_URL,
            purpose = "live redirect auth check",
            bearerToken = SecretToken("hf_live_dummy_token_not_valid")
        ).use { resp ->
            assertEquals(HttpURLConnection.HTTP_OK, resp.code)
            val sample = ByteArray(SAMPLE_BYTE_COUNT)
            assertTrue(resp.inputStream.read(sample) > 0)
        }

        assertTrue(hops.size >= 2, "Expected at least one redirect hop, got $hops")
        assertEquals("huggingface.co", hops.first().first.host)
        assertTrue(hops.first().second, "Initial huggingface.co hop should carry Authorization")
        val finalHop = hops.last()
        assertFalse(isHuggingFaceHost(finalHop.first.host), "Expected cross-host redirect, got ${finalHop.first.host}")
        assertFalse(finalHop.second, "Cross-host hop to ${finalHop.first.host} must not carry Authorization")
        assertTrue(hops.filterNot { isHuggingFaceHost(it.first.host) }.all { !it.second })
    }

    @Test
    fun anonymousMedGemmaRequestThroughRepositoryShowsClearUserMessage() {
        val client = NetworkClient(NetworkActivity(now = { 0L }))
        client.open(
            url = Models.MEDGEMMA_2_E4B.url,
            purpose = "live medgemma anonymous probe",
            bearerToken = null
        ).use { resp ->
            assertEquals(HttpURLConnection.HTTP_UNAUTHORIZED, resp.code)
            assertEquals("GatedRepo", resp.header("x-error-code"))
        }
        assertMedGemmaMetadataGated(client)

        val dir = checkNotNull(tempDir)
        val anonymousRepo = AndroidModelRepository(dir, client, InMemoryHfTokenStore())
        val missingError = assertFailsWith<ModelAuthException> {
            runBlocking { anonymousRepo.downloadProgress(Models.MEDGEMMA_2_E4B).toList() }
        }
        assertEquals(ModelAuthFailure.MISSING_TOKEN, missingError.reason)
        assertEquals(modelAuthErrorMessage(ModelAuthFailure.MISSING_TOKEN), missingError.message)
        assertTrue(missingError.message.orEmpty().contains("Hugging Face token"))
        assertTrue(missingError.message.orEmpty().contains("huggingface.co"))
        assertFalse(missingError.message.orEmpty().contains("401"))

        val dummyToken = "hf_live_invalid_token_check"
        val rejectedRepo = AndroidModelRepository(dir, client, InMemoryHfTokenStore(SecretToken(dummyToken)))
        val rejectedError = assertFailsWith<ModelAuthException> {
            runBlocking { rejectedRepo.downloadProgress(Models.MEDGEMMA_2_E4B).toList() }
        }
        assertEquals(ModelAuthFailure.UNAUTHORIZED, rejectedError.reason)
        assertEquals(modelAuthErrorMessage(ModelAuthFailure.UNAUTHORIZED), rejectedError.message)
        assertTrue(rejectedError.message.orEmpty().contains("rejected"))
        assertTrue(rejectedError.message.orEmpty().contains("huggingface.co"))
        assertFalse(rejectedError.message.orEmpty().contains("401"))
        assertFalse(rejectedError.message.orEmpty().contains(dummyToken))
    }

    private fun assertMedGemmaMetadataGated(client: NetworkClient) {
        val body = client.open(
            url = MEDGEMMA_MODEL_API_URL,
            purpose = "live medgemma metadata check",
            bearerToken = null
        ).use { resp ->
            assertEquals(HttpURLConnection.HTTP_OK, resp.code)
            resp.inputStream.bufferedReader().use { it.readText() }
        }
        val metadata = Json.parseToJsonElement(body).jsonObject
        val gated = metadata["gated"]
        assertTrue(gated is JsonPrimitive && gated !is JsonNull, "Expected gated field, got $gated")
        assertNotEquals(false, gated.booleanOrNull, "Expected gated != false, got $gated")
        assertFalse(gated.content.equals("false", ignoreCase = true), "Expected gated != false, got $gated")
        assertTrue(gated.content.isNotBlank(), "Expected non-blank gated value, got $gated")

        val siblings = metadata["siblings"]?.jsonArray.orEmpty()
            .mapNotNull { it.jsonObject["rfilename"]?.jsonPrimitive?.contentOrNull }
        assertTrue(
            Models.MEDGEMMA_2_E4B.fileName in siblings,
            "Expected ${Models.MEDGEMMA_2_E4B.fileName} in siblings, got $siblings"
        )
    }
}
