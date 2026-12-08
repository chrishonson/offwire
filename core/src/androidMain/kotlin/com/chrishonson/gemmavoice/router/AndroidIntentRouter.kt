package com.chrishonson.gemmavoice.router

import android.content.Context
import android.os.SystemClock
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.EmbeddingEngine
import com.google.ai.edge.litertlm.EmbeddingEngineConfig
import com.google.ai.edge.litertlm.EmbeddingOptions
import com.google.ai.edge.litertlm.InputData
import java.io.File
import java.text.Normalizer

/**
 * The router's files in the core assets: all-MiniLM-L6-v2 fine-tuned on the router's training sentences
 * (scripts/eval/finetune_router.py), as int8 LiteRT-LM (scripts/eval/export_litertlm.py; LFS, and
 * scripts/fetch-router-model.sh puts it in place), its WordPiece vocab and the fitted layer.
 */
const val ROUTER_ASSET_DIR = "router"
const val ROUTER_MODEL_ASSET = "$ROUTER_ASSET_DIR/all-MiniLM-L6-v2-router-int8.litertlm"
const val ROUTER_VOCAB_ASSET = "$ROUTER_ASSET_DIR/vocab.txt"
const val ROUTER_CONFIG_ASSET = "$ROUTER_ASSET_DIR/embed-all-MiniLM-L6-v2-router-int8-mlp.json"

private const val THREADS = 1

/** NFD for the tokenizer's accent stripping. */
fun nfd(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFD)

/**
 * The router's MiniLM on LiteRT-LM's EmbeddingEngine, the library that runs Gemma: it tokenizes, encodes, mean-pools
 * and L2-normalizes, as LitertlmEncoder in scripts/eval/embed_router.py does. One thread, one message at a time.
 * [tokenizer] only cuts a message to the model's 128 tokens first, which the engine does not do from Android.
 */
class LiteRtLmEncoder(
    modelPath: String,
    cacheDir: String,
    private val tokenizer: WordPieceTokenizer
) : SentenceEncoder, AutoCloseable {
    private val engine = EmbeddingEngine(
        EmbeddingEngineConfig(modelPath = modelPath, backend = Backend.CPU(threadCount = THREADS), cacheDir = cacheDir)
    ).apply { initialize() }
    private val options = EmbeddingOptions(normalize = true, insertSpecialTokens = true)

    override fun encode(text: String): FloatArray =
        engine.computeEmbedding(listOf(InputData.Text(tokenizer.truncate(text))), options).embedding

    override fun close() = engine.close()
}

/**
 * The router the app runs, loaded from the core assets on first use. The engine opens a file, not an asset, so the
 * model is copied out of the APK once per install or update. [warmUp] runs it once, off the main thread, while Gemma
 * loads.
 */
class AndroidIntentRouter(private val context: Context) : TurnRouter, AutoCloseable {
    private var loaded: Pair<EmbeddingIntentRouter, LiteRtLmEncoder>? = null

    @Synchronized
    override fun warmUp() {
        router().decide("hello")
    }

    @Synchronized
    override fun decide(transcript: String): RouteDecision = router().decide(transcript)

    private fun router(): EmbeddingIntentRouter = loaded?.first ?: load().also { loaded = it }.first

    private fun load(): Pair<EmbeddingIntentRouter, LiteRtLmEncoder> {
        val assets = context.assets
        val vocab = parseVocab(assets.open(ROUTER_VOCAB_ASSET).bufferedReader().use { it.readText() })
        val config = parseRouterConfig(assets.open(ROUTER_CONFIG_ASSET).bufferedReader().use { it.readText() })
        val encoder = LiteRtLmEncoder(modelFile().path, context.cacheDir.path, WordPieceTokenizer(vocab, ::nfd))
        return EmbeddingIntentRouter(config, encoder, SystemClock::elapsedRealtime) to encoder
    }

    /** The model asset as a file, copied again when the app was installed or updated after the last copy. */
    private fun modelFile(): File {
        val file = File(context.noBackupFilesDir, ROUTER_MODEL_ASSET)
        val installed = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
        if (!file.isFile || file.lastModified() < installed) {
            file.parentFile?.mkdirs()
            val partial = File(file.path + ".partial")
            context.assets.open(ROUTER_MODEL_ASSET).use { input -> partial.outputStream().use { input.copyTo(it) } }
            check(partial.renameTo(file)) { "could not move $partial to $file" }
        }
        return file
    }

    @Synchronized
    override fun close() {
        loaded?.second?.close()
        loaded = null
    }
}
