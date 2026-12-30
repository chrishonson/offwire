package com.chrishonson.gemmavoice.model

import kotlin.test.Test
import kotlin.test.assertTrue

class ModelSpecTest {
    // A download must match sizeBytes, so a file replaced on a branch breaks every new install.
    @Test
    fun languageModelsDownloadFromAPinnedRevision() {
        val pinned = Regex("^https://huggingface\\.co/[^/]+/[^/]+/resolve/[0-9a-f]{40}/[^/]+$")

        Models.GEMMA.forEach { spec ->
            assertTrue(pinned.matches(spec.url), "${spec.id} follows a moving branch: ${spec.url}")
        }
    }
}
