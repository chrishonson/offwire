package com.chrishonson.gemmavoice.model

import com.chrishonson.gemmavoice.router.ROUTER_MODEL_ASSET
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/** The router's encoder (25 MB, card 369) is the one .litertlm the app bundles; Gemma is always downloaded. */
private const val ROUTER_MODEL_PATH = "core/src/androidMain/assets/$ROUTER_MODEL_ASSET"
private const val ROUTER_MODEL_MAX_BYTES = 50_000_000L

class NoModelFileTest {

    private fun findRepoRoot(): File {
        var dir: File? = File(".").canonicalFile
        while (dir != null) {
            if (File(dir, "settings.gradle.kts").exists()) {
                return dir
            }
            dir = dir.parentFile
        }
        error("Could not find repo root from ${File(".").canonicalPath}")
    }

    @Test
    fun noLitertlmModelFilesCommittedOrBundled() {
        val root = findRepoRoot()
        val foundFiles = mutableListOf<File>()

        fun scan(dir: File) {
            val children = dir.listFiles() ?: return
            for (file in children) {
                if (file.isDirectory) {
                    val name = file.name
                    if (name == "build" || name == ".gradle" || name == ".git") {
                        continue
                    }
                    scan(file)
                } else if (file.name.endsWith(".litertlm") && !isRouterModel(root, file)) {
                    foundFiles.add(file)
                }
            }
        }
        scan(root)

        assertTrue(
            foundFiles.isEmpty(),
            "No *.litertlm files should exist in the repository outside build/. Found: $foundFiles"
        )
    }

    @Test
    fun noLitertlmModelFilesInAnyAssetsOrResourcesDirs() {
        val root = findRepoRoot()
        val foundFiles = mutableListOf<File>()

        fun scan(dir: File) {
            val children = dir.listFiles() ?: return
            for (file in children) {
                if (file.isDirectory) {
                    scan(file)
                } else if (file.name.endsWith(".litertlm") && !isRouterModel(root, file)) {
                    val path = file.canonicalPath
                    if (path.contains("/assets/") || path.contains("/resources/")) {
                        foundFiles.add(file)
                    }
                }
            }
        }
        scan(root)

        assertTrue(
            foundFiles.isEmpty(),
            "No *.litertlm files should exist under any assets or resources directory. Found: $foundFiles"
        )
    }

    @Test
    fun theRouterModelIsSmall() {
        val router = File(findRepoRoot(), ROUTER_MODEL_PATH)
        assertTrue(router.isFile && router.length() < ROUTER_MODEL_MAX_BYTES, "$router: ${router.length()} bytes")
    }

    /** The router asset where the app keeps it, or as the build merges it into an assets folder. */
    private fun isRouterModel(root: File, file: File): Boolean =
        file.canonicalFile == File(root, ROUTER_MODEL_PATH).canonicalFile ||
            file.invariantSeparatorsPath.let { "/assets/" in it && it.endsWith("/$ROUTER_MODEL_ASSET") }

    @Test
    fun gemmaModelUrlPointsToHuggingFace() {
        assertTrue(
            Models.GEMMA_4_E2B.url.startsWith("https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/"),
            "Model URL must start with expected prefix but was ${Models.GEMMA_4_E2B.url}"
        )
    }
}
