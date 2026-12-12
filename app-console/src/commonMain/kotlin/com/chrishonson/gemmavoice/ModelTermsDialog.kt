package com.chrishonson.gemmavoice

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.chrishonson.gemmavoice.model.ModelSpec
import com.chrishonson.gemmavoice.model.ModelTerms

private val TermsSpacing = 12.dp

/**
 * Shown when the user picks a model with terms they have not agreed to. Nothing switches or downloads until
 * [onAgree]; [onDecline] and dismissing keep the current model. The body scrolls between the title and the pinned
 * buttons, and I agree stays disabled until it has been scrolled to the end, so the notice and disclaimer are on
 * screen before anyone can agree, at any font scale.
 */
@Composable
fun ModelTermsDialog(
    model: ModelSpec,
    terms: ModelTerms,
    onAgree: () -> Unit,
    onDecline: () -> Unit
) {
    val uriHandler = LocalUriHandler.current
    val scroll = rememberScrollState()
    val readToEnd = !scroll.canScrollForward
    AlertDialog(
        onDismissRequest = onDecline,
        modifier = Modifier.testTag("model-terms-dialog"),
        title = { Text("${model.displayName}: ${terms.title}") },
        text = {
            Column(
                modifier = Modifier.testTag("model-terms-body").verticalScroll(scroll),
                verticalArrangement = Arrangement.spacedBy(TermsSpacing)
            ) {
                Text(terms.summary, style = MaterialTheme.typography.bodyMedium)
                Text(terms.notice, style = MaterialTheme.typography.bodyMedium)
                Text(
                    terms.disclaimer,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("model-terms-disclaimer")
                )
                Text(
                    text = terms.url,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.tertiary,
                    textDecoration = TextDecoration.Underline,
                    modifier = Modifier
                        .testTag("model-terms-link")
                        .clickable { uriHandler.openUri(terms.url) }
                )
            }
        },
        confirmButton = {
            Button(onClick = onAgree, enabled = readToEnd, modifier = Modifier.testTag("model-terms-agree")) {
                Text("I agree")
            }
        },
        dismissButton = {
            TextButton(onClick = onDecline, modifier = Modifier.testTag("model-terms-decline")) {
                Text("Decline")
            }
        }
    )
}
