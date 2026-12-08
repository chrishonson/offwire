package com.chrishonson.gemmavoice.model

import com.chrishonson.gemmavoice.chat.ChatIntent
import com.chrishonson.gemmavoice.chat.ChatState
import com.chrishonson.gemmavoice.chat.ChatStore
import com.chrishonson.gemmavoice.chat.FakeAudioStream
import com.chrishonson.gemmavoice.chat.FakeLlmEngine
import com.chrishonson.gemmavoice.chat.FakeMicPermission
import com.chrishonson.gemmavoice.chat.FakeSpeechSynthesizer
import com.chrishonson.gemmavoice.chat.FakeSpeechToText
import com.chrishonson.gemmavoice.chat.ModelStatus
import com.chrishonson.gemmavoice.net.FileNetworkLogSink
import com.chrishonson.gemmavoice.net.NetworkActivity
import com.chrishonson.gemmavoice.net.NetworkClient
import com.chrishonson.gemmavoice.net.isAuthorizedHuggingFaceUrl
import com.chrishonson.gemmavoice.net.isHuggingFaceHost
import com.chrishonson.gemmavoice.security.EncryptedHfTokenStore
import com.chrishonson.gemmavoice.security.InMemoryHfTokenStore
import com.chrishonson.gemmavoice.security.SecretToken
import com.chrishonson.gemmavoice.security.AesGcmVaultCipher
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.URL
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class GatedModelDownloadTest {
    private val servers = mutableListOf<HttpServer>()
    private lateinit var tempDir: File

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(Dispatchers.Default)
        tempDir = Files.createTempDirectory("gated-download-test").toFile()
    }

    @AfterTest
    fun tearDown() {
        servers.forEach { it.stop(0) }
        servers.clear()
        tempDir.deleteRecursively()
        Dispatchers.resetMain()
    }

    private fun startServer(host: String = "127.0.0.1", configure: (HttpServer) -> Unit): HttpServer {
        val server = HttpServer.create(InetSocketAddress(host, 0), 0)
        configure(server)
        server.start()
        servers += server
        return server
    }

    private fun gatedSpec(url: String): ModelSpec = ModelSpec(
        id = "medgemma-test",
        displayName = "MedGemma 2 E4B",
        url = url,
        fileName = "medgemma-2-e4b-it.litertlm",
        sizeBytes = 0L,
        gated = true
    )

    private fun publicSpec(url: String, sizeBytes: Long = 0L): ModelSpec = ModelSpec(
        id = "gemma-public-test",
        displayName = "Gemma Public",
        url = url,
        fileName = "gemma-public.litertlm",
        sizeBytes = sizeBytes,
        gated = false
    )

    @Test
    fun gatedEndpointReturns401WithoutAuthAnd200WithBearerTokenAndLoadsModel() = runBlocking {
        val secret = "hf_test_valid_token_9911"
        val payload = "mock-medgemma-litertlm-payload-bytes".encodeToByteArray()
        val observedAuth = mutableListOf<String?>()
        val server = startServer { srv ->
            srv.createContext("/medgemma.litertlm") { exchange ->
                val auth = exchange.requestHeaders.getFirst("Authorization")
                observedAuth += auth
                if (auth == "Bearer $secret") {
                    exchange.sendResponseHeaders(HttpURLConnection.HTTP_OK, payload.size.toLong())
                    exchange.responseBody.use { it.write(payload) }
                } else {
                    exchange.sendResponseHeaders(HttpURLConnection.HTTP_UNAUTHORIZED, -1L)
                    exchange.responseBody.close()
                }
            }
        }
        val spec = gatedSpec("http://127.0.0.1:${server.address.port}/medgemma.litertlm")
        val client = NetworkClient(NetworkActivity(now = { 0L })) { it.host == "127.0.0.1" }
        client.open(spec.url, "unauthenticated probe").use { resp ->
            assertEquals(HttpURLConnection.HTTP_UNAUTHORIZED, resp.code)
        }
        val tokenStore = InMemoryHfTokenStore(SecretToken(secret))
        val repo = AndroidModelRepository(tempDir, client, tokenStore)
        val engine = FakeLlmEngine()
        val store = ChatStore(
            engine = engine,
            repo = repo,
            audioStream = FakeAudioStream(),
            synthesizer = FakeSpeechSynthesizer(),
            micPermission = FakeMicPermission(granted = true),
            stt = FakeSpeechToText(),
            models = listOf(spec),
            voiceSpec = null,
            networkActivity = NetworkActivity(now = { 0L }),
            hfTokenStore = tokenStore
        )

        store.dispatch(ChatIntent.DownloadModel)
        store.dispatch(ChatIntent.ConfirmDownload)
        withTimeout(5_000L) {
            store.state.first { it.modelStatus is ModelStatus.Ready || it.modelStatus is ModelStatus.Error }
        }

        assertEquals(listOf<String?>(null, "Bearer $secret"), observedAuth)
        assertTrue(repo.isDownloaded(spec))
        assertEquals(ModelStatus.Ready, store.state.value.modelStatus)
        assertEquals(listOf(repo.modelPath(spec)), engine.loadedPaths)
        assertContentEquals(payload, File(repo.modelPath(spec)).readBytes())
        store.onCleared()
    }

    @Test
    fun mockedGatedEndpointRejectsMissingAndInvalidTokensWithClearMessage() {
        val secret = "hf_wrong_token_abc"
        val server = startServer { srv ->
            srv.createContext("/gated.litertlm") { exchange ->
                val auth = exchange.requestHeaders.getFirst("Authorization")
                val code = if (auth == "Bearer hf_right_token") {
                    HttpURLConnection.HTTP_OK
                } else {
                    HttpURLConnection.HTTP_UNAUTHORIZED
                }
                exchange.sendResponseHeaders(code, -1L)
                exchange.responseBody.close()
            }
        }
        val spec = gatedSpec("http://127.0.0.1:${server.address.port}/gated.litertlm")
        val client = NetworkClient(NetworkActivity(now = { 0L })) { it.host == "127.0.0.1" }

        val missingRepo = AndroidModelRepository(tempDir, client, InMemoryHfTokenStore())
        val missingError = assertFailsWith<ModelAuthException> {
            runBlocking { missingRepo.downloadProgress(spec).toList() }
        }
        assertEquals(ModelAuthFailure.MISSING_TOKEN, missingError.reason)
        assertFalse(missingError.message.orEmpty().contains("401"))

        val invalidRepo = AndroidModelRepository(tempDir, client, InMemoryHfTokenStore(SecretToken(secret)))
        val authError = assertFailsWith<ModelAuthException> {
            runBlocking { invalidRepo.downloadProgress(spec).toList() }
        }
        assertEquals(ModelAuthFailure.UNAUTHORIZED, authError.reason)
        assertTrue(authError.message.orEmpty().contains("huggingface.co"))
        assertFalse(authError.message.orEmpty().contains("401"))
        assertFalse(authError.message.orEmpty().contains(secret))
    }

    @Test
    fun forbidden403MapsToTermsAcceptanceMessageWithoutLeakingToken() {
        val secret = "hf_unaccepted_terms_token"
        val server = startServer { srv ->
            srv.createContext("/gated403.litertlm") { exchange ->
                exchange.sendResponseHeaders(HttpURLConnection.HTTP_FORBIDDEN, -1L)
                exchange.responseBody.close()
            }
        }
        val spec = gatedSpec("http://127.0.0.1:${server.address.port}/gated403.litertlm")
        val client = NetworkClient(NetworkActivity(now = { 0L })) { it.host == "127.0.0.1" }
        val repo = AndroidModelRepository(tempDir, client, InMemoryHfTokenStore(SecretToken(secret)))

        val error = assertFailsWith<ModelAuthException> {
            runBlocking { repo.downloadProgress(spec).toList() }
        }
        assertEquals(ModelAuthFailure.FORBIDDEN, error.reason)
        assertTrue(error.message.orEmpty().contains("Accept the model terms on huggingface.co"))
        assertFalse(error.message.orEmpty().contains("403"))
        assertFalse(error.message.orEmpty().contains(secret))
    }

    @Test
    fun crossHostRedirectDropsAuthorizationHeader() {
        val secret = "hf_redirect_secret_5544"
        val payload = "cdn-payload-bytes".encodeToByteArray()
        var hfServerAuth: String? = null
        var cdnServerAuth: String? = "NOT_CALLED"

        val cdnServer = startServer(host = "localhost") { srv ->
            srv.createContext("/cdn/model.litertlm") { exchange ->
                cdnServerAuth = exchange.requestHeaders.getFirst("Authorization")
                exchange.sendResponseHeaders(HttpURLConnection.HTTP_OK, payload.size.toLong())
                exchange.responseBody.use { it.write(payload) }
            }
        }
        val hfServer = startServer(host = "127.0.0.1") { srv ->
            srv.createContext("/resolve/main/model.litertlm") { exchange ->
                hfServerAuth = exchange.requestHeaders.getFirst("Authorization")
                exchange.responseHeaders.add(
                    "Location",
                    "http://localhost:${cdnServer.address.port}/cdn/model.litertlm"
                )
                exchange.sendResponseHeaders(HttpURLConnection.HTTP_MOVED_TEMP, -1L)
                exchange.responseBody.close()
            }
        }
        val spec = gatedSpec("http://127.0.0.1:${hfServer.address.port}/resolve/main/model.litertlm")
        val client = NetworkClient(NetworkActivity(now = { 0L })) { it.host == "127.0.0.1" }
        val repo = AndroidModelRepository(tempDir, client, InMemoryHfTokenStore(SecretToken(secret)))

        val emissions = runBlocking { repo.downloadProgress(spec).toList() }

        assertEquals("Bearer $secret", hfServerAuth)
        assertNull(cdnServerAuth)
        assertEquals(payload.size.toLong(), emissions.last().totalBytes)
        assertContentEquals(payload, File(repo.modelPath(spec)).readBytes())
    }

    @Test
    fun sameHostRedirectKeepsAuthorizationHeader() {
        val secret = "hf_same_host_secret"
        val payload = "same-host-bytes".encodeToByteArray()
        val authByPath = mutableMapOf<String, String?>()

        val server = startServer(host = "127.0.0.1") { srv ->
            srv.createContext("/step1") { exchange ->
                authByPath["/step1"] = exchange.requestHeaders.getFirst("Authorization")
                exchange.responseHeaders.add("Location", "/step2")
                exchange.sendResponseHeaders(307, -1L)
                exchange.responseBody.close()
            }
            srv.createContext("/step2") { exchange ->
                authByPath["/step2"] = exchange.requestHeaders.getFirst("Authorization")
                exchange.sendResponseHeaders(HttpURLConnection.HTTP_OK, payload.size.toLong())
                exchange.responseBody.use { it.write(payload) }
            }
        }
        val spec = gatedSpec("http://127.0.0.1:${server.address.port}/step1")
        val client = NetworkClient(NetworkActivity(now = { 0L })) { it.host == "127.0.0.1" }
        val repo = AndroidModelRepository(tempDir, client, InMemoryHfTokenStore(SecretToken(secret)))

        runBlocking { repo.downloadProgress(spec).toList() }

        assertEquals("Bearer $secret", authByPath["/step1"])
        assertEquals("Bearer $secret", authByPath["/step2"])
        assertContentEquals(payload, File(repo.modelPath(spec)).readBytes())
    }

    @Test
    fun nonHuggingFaceHostNeverReceivesTokenWithDefaultClientMatcher() {
        val secret = "hf_never_send_to_non_hf"
        var receivedAuth: String? = "UNSET"
        val server = startServer(host = "127.0.0.1") { srv ->
            srv.createContext("/public") { exchange ->
                receivedAuth = exchange.requestHeaders.getFirst("Authorization")
                exchange.sendResponseHeaders(HttpURLConnection.HTTP_OK, 2L)
                exchange.responseBody.use { it.write(byteArrayOf(1, 2)) }
            }
        }
        val client = NetworkClient(NetworkActivity(now = { 0L }))
        client.open(
            url = "http://127.0.0.1:${server.address.port}/public",
            purpose = "test",
            bearerToken = SecretToken(secret)
        ).use { resp ->
            assertEquals(HttpURLConnection.HTTP_OK, resp.code)
        }
        assertNull(receivedAuth)

        assertTrue(isHuggingFaceHost("huggingface.co"))
        assertTrue(isHuggingFaceHost("cdn-lfs.huggingface.co"))
        assertTrue(isHuggingFaceHost("HUGGINGFACE.CO."))
        assertFalse(isHuggingFaceHost("cas-bridge.xethub.hf.co"))
        assertFalse(isHuggingFaceHost("evilhuggingface.co"))
        assertFalse(isHuggingFaceHost("huggingface.co.evil.com"))
        assertTrue(isAuthorizedHuggingFaceUrl(URL("https://huggingface.co/litert-community/model")))
        assertTrue(isAuthorizedHuggingFaceUrl(URL("https://cdn-lfs-us-1.huggingface.co/blob")))
        assertFalse(isAuthorizedHuggingFaceUrl(URL("http://huggingface.co/insecure")))
        assertFalse(isAuthorizedHuggingFaceUrl(URL("https://cas-bridge.xethub.hf.co/blob")))
    }

    @Test
    fun anonymousPublicDownloadSendsNoAuthHeaderEvenWhenTokenIsSaved() {
        val secret = "hf_saved_but_unused_for_gemma4"
        val payload = "public-gemma-4-bytes".encodeToByteArray()
        var receivedAuth: String? = "UNSET"
        val server = startServer { srv ->
            srv.createContext("/gemma4.litertlm") { exchange ->
                receivedAuth = exchange.requestHeaders.getFirst("Authorization")
                exchange.sendResponseHeaders(HttpURLConnection.HTTP_OK, payload.size.toLong())
                exchange.responseBody.use { it.write(payload) }
            }
        }
        val spec = publicSpec("http://127.0.0.1:${server.address.port}/gemma4.litertlm", sizeBytes = 0L)
        val client = NetworkClient(NetworkActivity(now = { 0L })) { it.host == "127.0.0.1" }
        val repo = AndroidModelRepository(tempDir, client, InMemoryHfTokenStore(SecretToken(secret)))

        val progress = runBlocking { repo.downloadProgress(spec).toList() }

        assertNull(receivedAuth)
        assertEquals(payload.size.toLong(), progress.last().totalBytes)
        assertEquals(payload.size.toLong(), progress.last().bytesDownloaded)
        assertTrue(repo.isDownloaded(spec))
    }

    @Test
    fun tokenIsNeverLoggedInNetworkActivityToStringOrSourceFiles() {
        val secret = "hf_super_secret_token_do_not_log"
        val payload = "model-data".encodeToByteArray()
        val server = startServer { srv ->
            srv.createContext("/model") { exchange ->
                exchange.sendResponseHeaders(HttpURLConnection.HTTP_OK, payload.size.toLong())
                exchange.responseBody.use { it.write(payload) }
            }
        }
        val logFile = File(tempDir, "network-log.jsonl")
        val activity = NetworkActivity(now = { 100L }, sink = FileNetworkLogSink(logFile))
        val token = SecretToken(secret)
        val memoryStore = InMemoryHfTokenStore(token)
        val encryptedStore = EncryptedHfTokenStore(
            File(tempDir, "token.bin"),
            AesGcmVaultCipher(AesGcmVaultCipher.generateKey())
        ).apply { save(token) }

        assertFalse(token.toString().contains(secret))
        assertFalse(memoryStore.toString().contains(secret))
        assertFalse(encryptedStore.toString().contains(secret))
        assertFalse(ChatIntent.SaveHfToken(token).toString().contains(secret))
        assertFalse(ChatState(hasHfToken = true).toString().contains(secret))

        val client = NetworkClient(activity) { it.host == "127.0.0.1" }
        val repo = AndroidModelRepository(tempDir, client, encryptedStore)
        runBlocking { repo.downloadProgress(gatedSpec("http://127.0.0.1:${server.address.port}/model")).toList() }

        assertFalse(logFile.readText().contains(secret))
        assertFalse(activity.entries.value.joinToString("\n").contains(secret))

        val repoRoot = findRepoRoot()
        listOf(
            "core/src/commonMain/kotlin/com/chrishonson/gemmavoice/security/HfTokenStore.kt",
            "core/src/androidMain/kotlin/com/chrishonson/gemmavoice/security/EncryptedHfTokenStore.kt",
            "core/src/androidMain/kotlin/com/chrishonson/gemmavoice/net/NetworkClient.kt",
            "core/src/androidMain/kotlin/com/chrishonson/gemmavoice/model/AndroidModelRepository.kt"
        ).forEach { relPath ->
            val source = File(repoRoot, relPath).readText()
            assertFalse(source.contains("android.util.Log"), "$relPath must not import android.util.Log")
            assertFalse(source.contains("Log."), "$relPath must not call Log.*")
            assertFalse(source.contains("println("), "$relPath must not call println")
        }
    }

    private fun findRepoRoot(): File {
        var dir: File? = File(".").canonicalFile
        while (dir != null) {
            if (File(dir, "settings.gradle.kts").exists()) return dir
            dir = dir.parentFile
        }
        error("Could not locate repo root")
    }
}
