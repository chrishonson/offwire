package com.chrishonson.gemmavoice.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.chrishonson.gemmavoice.Lcars
import com.chrishonson.gemmavoice.console.resources.Res
import com.chrishonson.gemmavoice.console.resources.hai_def_terms_link_label
import com.chrishonson.gemmavoice.console.resources.hai_def_terms_notice
import com.chrishonson.gemmavoice.console.resources.hai_def_terms_url
import com.chrishonson.gemmavoice.limits.APACHE_LICENSE_URL
import com.chrishonson.gemmavoice.limits.MODEL_LICENSE_NOTICE
import org.jetbrains.compose.resources.stringResource

private val NoticeSpacing = 4.dp

@Composable
fun ModelLicenseNotice(
    modifier: Modifier = Modifier,
    gated: Boolean = false
) {
    val uriHandler = LocalUriHandler.current
    val noticeText = if (gated) stringResource(Res.string.hai_def_terms_notice) else MODEL_LICENSE_NOTICE
    val linkLabel = if (gated) stringResource(Res.string.hai_def_terms_link_label) else "Apache License 2.0"
    val linkUrl = if (gated) stringResource(Res.string.hai_def_terms_url) else APACHE_LICENSE_URL

    Column(
        modifier = modifier.testTag("model-license-notice"),
        verticalArrangement = Arrangement.spacedBy(NoticeSpacing)
    ) {
        Text(
            text = noticeText,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = linkLabel,
            style = MaterialTheme.typography.labelMedium,
            color = Color(Lcars.SUNFLOWER),
            textDecoration = TextDecoration.Underline,
            modifier = Modifier.clickable {
                uriHandler.openUri(linkUrl)
            }
        )
    }
}
