package com.chrishonson.gemmavoice

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteraction

/** Base for shared Compose UI tests. Android runs them under Robolectric; iOS runs them natively. */
expect abstract class ComposeUiTest()

/** What a screen reader reads for this node: its content descriptions, then its text, merged from descendants. */
fun SemanticsNodeInteraction.spokenLabels(): List<String> {
    val config = fetchSemanticsNode().config
    return config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
        config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
}
