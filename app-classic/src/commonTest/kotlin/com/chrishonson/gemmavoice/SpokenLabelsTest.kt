package com.chrishonson.gemmavoice

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import com.chrishonson.gemmavoice.chat.ChatIntent
import com.chrishonson.gemmavoice.chat.ChatState
import com.chrishonson.gemmavoice.chat.LimitsButton
import com.chrishonson.gemmavoice.chat.LivePhase
import com.chrishonson.gemmavoice.chat.LiveVoicePanel
import com.chrishonson.gemmavoice.chat.ModelStatus
import com.chrishonson.gemmavoice.settings.SettingsScreen
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class SpokenLabelsTest : ComposeUiTest() {

    @Test
    fun limitsButtonIsAnnouncedOnce() = runComposeUiTest {
        setContent { GemmaVoiceTheme { LimitsButton(onClick = {}) } }

        assertEquals(listOf("Limits"), onNodeWithTag("limits-button").spokenLabels())
    }

    @Test
    fun settingsSwitchRowsAreOneLabeledSwitchEach() = runComposeUiTest {
        val intents = mutableListOf<ChatIntent>()
        setContent {
            GemmaVoiceTheme {
                SettingsScreen(
                    state = ChatState(showResourceMeter = true, thinking = false),
                    onIntent = intents::add,
                    onBack = {}
                )
            }
        }

        assertEquals(2, onAllNodes(isToggleable()).fetchSemanticsNodes().size)
        onNodeWithTag("resourceMeterSwitch")
            .assert(hasRole(Role.Switch))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
        assertEquals(
            listOf("Resource meter", "Show CPU and memory while responding"),
            onNodeWithTag("resourceMeterSwitch").spokenLabels()
        )
        onNodeWithTag("thinkingSwitch")
            .assert(hasRole(Role.Switch))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))
        assertEquals(
            listOf("Thinking", "Reason before answering. Replies start later."),
            onNodeWithTag("thinkingSwitch").spokenLabels()
        )

        onNodeWithTag("resourceMeterSwitch").performClick()
        onNodeWithTag("thinkingSwitch").performClick()
        assertEquals(listOf(ChatIntent.ToggleResourceMeter, ChatIntent.ToggleThinking), intents)
    }

    @Test
    fun benchmarkButtonSaysWhatItOpens() = runComposeUiTest {
        setContent {
            GemmaVoiceTheme {
                SettingsScreen(
                    state = ChatState(modelStatus = ModelStatus.Ready),
                    onIntent = {},
                    onBack = {},
                    onOpenBenchmark = {}
                )
            }
        }

        assertEquals(listOf("Open benchmark"), onNodeWithTag("openBenchmark").spokenLabels())
    }

    @Test
    fun livePanelTapSaysWhatItDoes() = runComposeUiTest {
        var phase by mutableStateOf(LivePhase.SPEAKING)
        setContent {
            GemmaVoiceTheme {
                LiveVoicePanel(
                    assistantName = "Orion",
                    phase = phase,
                    micMuted = false,
                    liveLevel = 0f,
                    onTap = {},
                    onEnd = {}
                )
            }
        }

        onNode(hasClickLabel("Interrupt")).assertExists()
        phase = LivePhase.LISTENING
        onNode(hasClickLabel("Send what I said")).assertExists()
    }

    private fun hasRole(role: Role) = SemanticsMatcher.expectValue(SemanticsProperties.Role, role)

    private fun hasClickLabel(label: String) = SemanticsMatcher("click label is '$label'") {
        it.config.getOrNull(SemanticsActions.OnClick)?.label == label
    }
}
