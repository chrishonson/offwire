package com.chrishonson.gemmavoice.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.chrishonson.gemmavoice.KeyShape
import com.chrishonson.gemmavoice.LabelTape
import com.chrishonson.gemmavoice.RockerButton
import com.chrishonson.gemmavoice.SteelHeader
import com.chrishonson.gemmavoice.ModelTermsDialog
import com.chrishonson.gemmavoice.chat.ChatIntent
import com.chrishonson.gemmavoice.chat.ChatState
import com.chrishonson.gemmavoice.chat.ModelStatus
import com.chrishonson.gemmavoice.chat.allowsModelSwitch
import com.chrishonson.gemmavoice.model.ModelSpec
import com.chrishonson.gemmavoice.model.formatDownloadSize
import com.chrishonson.gemmavoice.security.SecretToken

private val ScreenPadding = 16.dp
private val RowPadding = 18.dp
private val RowSpacing = 12.dp
private val TouchTargetHeight = 60.dp
private val ButtonPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp)

@Composable
fun SettingsScreen(
    state: ChatState,
    onIntent: (ChatIntent) -> Unit,
    onBack: () -> Unit,
    appVersion: String = "",
    /** Null hides the benchmark, as in release builds. */
    onOpenBenchmark: (() -> Unit)? = null
) {
    var showTokenDialog by remember { mutableStateOf(false) }

    if (showTokenDialog) {
        HfTokenDialog(
            hasExistingToken = state.hasHfToken,
            onSave = { token ->
                onIntent(ChatIntent.SaveHfToken(token))
                showTokenDialog = false
            },
            onDismiss = { showTokenDialog = false }
        )
    }

    state.termsToAccept?.let { model ->
        model.terms?.let { terms ->
            ModelTermsDialog(
                model = model,
                terms = terms,
                onAgree = { onIntent(ChatIntent.AcceptModelTerms) },
                onDecline = { onIntent(ChatIntent.DeclineModelTerms) }
            )
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            SteelHeader(
                title = "Settings",
                navigation = {
                    IconButton(onClick = onBack) {
                        Icon(imageVector = Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to chat")
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(ScreenPadding),
            verticalArrangement = Arrangement.spacedBy(RowSpacing)
        ) {
            LabelTape("Display")
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceVariant,
                contentColor = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .clickable { onIntent(ChatIntent.ToggleResourceMeter) }
                        .heightIn(min = TouchTargetHeight)
                        .padding(horizontal = RowPadding),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(RowSpacing)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Resource meter", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Show CPU and memory while responding",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = state.showResourceMeter,
                        onCheckedChange = { onIntent(ChatIntent.ToggleResourceMeter) },
                        modifier = Modifier.testTag("resourceMeterSwitch")
                    )
                }
            }
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceVariant,
                contentColor = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .clickable { onIntent(ChatIntent.ToggleThinking) }
                        .heightIn(min = TouchTargetHeight)
                        .padding(horizontal = RowPadding),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(RowSpacing)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Thinking", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Reason before answering. Replies start later.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = state.thinking,
                        onCheckedChange = { onIntent(ChatIntent.ToggleThinking) },
                        modifier = Modifier.testTag("thinkingSwitch")
                    )
                }
            }
            LabelTape("Model")
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceVariant,
                contentColor = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.selectableGroup()) {
                    state.models.forEach { model ->
                        ModelRow(
                            model = model,
                            selected = model.id == state.modelId,
                            enabled = state.modelStatus.allowsModelSwitch(),
                            onSelect = { onIntent(ChatIntent.SelectModel(model.id)) }
                        )
                    }
                }
            }
            LabelTape("Hugging Face")
            HfTokenCard(
                hasToken = state.hasHfToken,
                onOpenDialog = { showTokenDialog = true },
                onRemove = { onIntent(ChatIntent.RemoveHfToken) }
            )
            if (onOpenBenchmark != null) {
                LabelTape("Tools")
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = TouchTargetHeight)
                            .padding(horizontal = RowPadding),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(RowSpacing)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Benchmark", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Time ${state.modelName} on this device",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        RockerButton(
                            onClick = onOpenBenchmark,
                            enabled = state.modelStatus == ModelStatus.Ready,
                            modifier = Modifier.testTag("openBenchmark"),
                            contentPadding = ButtonPadding
                        ) {
                            Text("Open")
                        }
                    }
                }
            }
            if (appVersion.isNotBlank()) {
                Text(
                    "Version $appVersion",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .testTag("appVersion")
                )
            }
        }
    }
}

@Composable
private fun HfTokenCard(
    hasToken: Boolean,
    onOpenDialog: () -> Unit,
    onRemove: () -> Unit
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant,
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("hfTokenCard")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(RowPadding),
            verticalArrangement = Arrangement.spacedBy(RowSpacing)
        ) {
            Column {
                Text("Access token", style = MaterialTheme.typography.titleMedium)
                Text(
                    text = if (hasToken) {
                        "Token saved on this device (encrypted)"
                    } else {
                        "Not set. Required for gated models like MedGemma."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("hfTokenStatus")
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(RowSpacing)
            ) {
                RockerButton(
                    onClick = onOpenDialog,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = TouchTargetHeight)
                        .testTag(if (hasToken) "replaceHfToken" else "setHfToken"),
                    contentPadding = ButtonPadding
                ) {
                    Text(if (hasToken) "Replace" else "Set token")
                }
                if (hasToken) {
                    OutlinedButton(
                        onClick = onRemove,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = TouchTargetHeight)
                            .testTag("removeHfToken"),
                        shape = KeyShape,
                        contentPadding = ButtonPadding
                    ) {
                        Text("Remove")
                    }
                }
            }
        }
    }
}

@Composable
private fun HfTokenDialog(
    hasExistingToken: Boolean,
    onSave: (SecretToken) -> Unit,
    onDismiss: () -> Unit
) {
    var draft by remember { mutableStateOf("") }
    var visible by remember { mutableStateOf(false) }
    val trimmed = draft.trim()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = if (hasExistingToken) "Replace Hugging Face token" else "Hugging Face token",
                style = MaterialTheme.typography.headlineSmall
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(RowSpacing)) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    singleLine = true,
                    placeholder = { Text("hf_...") },
                    visualTransformation = if (visible) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    trailingIcon = {
                        IconButton(
                            onClick = { visible = !visible },
                            modifier = Modifier.testTag("toggleTokenVisibility")
                        ) {
                            Icon(
                                imageVector = if (visible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                contentDescription = if (visible) "Hide token" else "Show token"
                            )
                        }
                    },
                    keyboardOptions = KeyboardOptions(
                        autoCorrectEnabled = false,
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Done
                    ),
                    keyboardActions = KeyboardActions(
                        onDone = {
                            if (trimmed.isNotEmpty()) {
                                onSave(SecretToken(trimmed))
                            }
                        }
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("hfTokenInput")
                )
                Text(
                    text = "Stored encrypted on this device and sent only to huggingface.co " +
                        "for gated model downloads.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            RockerButton(
                onClick = {
                    if (trimmed.isNotEmpty()) {
                        onSave(SecretToken(trimmed))
                    }
                },
                enabled = trimmed.isNotEmpty(),
                modifier = Modifier
                    .heightIn(min = TouchTargetHeight)
                    .testTag("saveHfToken"),
                contentPadding = ButtonPadding
            ) {
                Text("Save", style = MaterialTheme.typography.labelLarge)
            }
        },
        dismissButton = {
            OutlinedButton(
                onClick = onDismiss,
                modifier = Modifier
                    .heightIn(min = TouchTargetHeight)
                    .testTag("cancelHfToken"),
                shape = KeyShape,
                contentPadding = ButtonPadding
            ) {
                Text("Cancel", style = MaterialTheme.typography.labelLarge)
            }
        }
    )
}

@Composable
private fun ModelRow(model: ModelSpec, selected: Boolean, enabled: Boolean, onSelect: () -> Unit) {
    val subtitle = if (model.sizeBytes > 0L) {
        "${formatDownloadSize(model.sizeBytes)} download"
    } else {
        "Requires Hugging Face token"
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect)
            .heightIn(min = TouchTargetHeight)
            .padding(horizontal = RowPadding)
            .testTag("model-${model.id}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(RowSpacing)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(model.displayName, style = MaterialTheme.typography.titleMedium)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        RadioButton(selected = selected, onClick = null, enabled = enabled)
    }
}
