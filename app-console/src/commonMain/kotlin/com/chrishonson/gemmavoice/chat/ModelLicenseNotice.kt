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
import com.chrishonson.gemmavoice.limits.APACHE_LICENSE_URL
import com.chrishonson.gemmavoice.limits.HAI_DEF_TERMS_LINK_LABEL
import com.chrishonson.gemmavoice.limits.HAI_DEF_TERMS_URL
import com.chrishonson.gemmavoice.limits.MEDGEMMA_LICENSE_NOTICE
import com.chrishonson.gemmavoice.limits.MODEL_LICENSE_NOTICE

private val NoticeSpacing = 4.dp

@Composable
fun ModelLicenseNotice(
    modifier: Modifier = Modifier,
    medGemma: Boolean = false
) {
    val uriHandler = LocalUriHandler.current
    val noticeText = if (medGemma) MEDGEMMA_LICENSE_NOTICE else MODEL_LICENSE_NOTICE
    val linkLabel = if (medGemma) HAI_DEF_TERMS_LINK_LABEL else "Apache License 2.0"
    val linkUrl = if (medGemma) HAI_DEF_TERMS_URL else APACHE_LICENSE_URL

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
