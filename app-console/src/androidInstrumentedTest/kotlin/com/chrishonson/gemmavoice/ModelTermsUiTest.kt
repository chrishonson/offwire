package com.chrishonson.gemmavoice

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.chrishonson.gemmavoice.chat.ChatIntent
import com.chrishonson.gemmavoice.chat.ChatState
import com.chrishonson.gemmavoice.chat.MissingSideload
import com.chrishonson.gemmavoice.chat.ModelStatus
import com.chrishonson.gemmavoice.limits.HAI_DEF_NOTICE
import com.chrishonson.gemmavoice.limits.HEALTH_NOTICE
import com.chrishonson.gemmavoice.limits.MEDGEMMA_LICENSE_NOTICE
import com.chrishonson.gemmavoice.limits.licenseNotices
import com.chrishonson.gemmavoice.limits.limitsSheetLines
import com.chrishonson.gemmavoice.model.Models
import com.chrishonson.gemmavoice.setup.SetupScreen
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.test.assertEquals

@RunWith(AndroidJUnit4::class)
class ModelTermsUiTest {
    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    private fun showDialog(intents: MutableList<ChatIntent>) {
        val state = ChatState(termsToAccept = Models.MEDGEMMA_2_E4B)
        composeTestRule.setContent {
            GemmaVoiceTheme {
                SetupScreen(state = state, onIntent = intents::add, onBack = {})
            }
        }
    }

    @Test
    fun theTermsDialogShowsTheTermsNoticeAndDisclaimer() {
        showDialog(mutableListOf())
        val terms = checkNotNull(Models.MEDGEMMA_2_E4B.terms)

        composeTestRule.onNodeWithTag("model-terms-dialog").assertIsDisplayed()
        composeTestRule.onNodeWithText(terms.summary).assertIsDisplayed()
        composeTestRule.onNodeWithText(HAI_DEF_NOTICE).performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText(HEALTH_NOTICE).performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("model-terms-link").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun agreeSendsAcceptModelTerms() {
        val intents = mutableListOf<ChatIntent>()
        showDialog(intents)

        composeTestRule.onNodeWithTag("model-terms-link").performScrollTo()
        composeTestRule.onNodeWithTag("model-terms-agree").assertIsEnabled().performClick()

        assertEquals(listOf<ChatIntent>(ChatIntent.AcceptModelTerms), intents)
    }

    @Test
    fun declineSendsDeclineModelTerms() {
        val intents = mutableListOf<ChatIntent>()
        showDialog(intents)

        composeTestRule.onNodeWithTag("model-terms-decline").performClick()

        assertEquals(listOf<ChatIntent>(ChatIntent.DeclineModelTerms), intents)
    }

    @Test
    fun noTermsNoDialog() {
        composeTestRule.setContent {
            GemmaVoiceTheme {
                SetupScreen(state = ChatState(), onIntent = {}, onBack = {})
            }
        }

        composeTestRule.onNodeWithTag("model-terms-dialog").assertDoesNotExist()
    }

    @Test
    fun theLicenseScreenListsMedGemmaWithItsTermsAndHealthNotice() {
        composeTestRule.setContent {
            GemmaVoiceTheme {
                LicensesSheet(licenses = licenseNotices(includeMedGemma = true))
            }
        }

        composeTestRule.onNodeWithText("MedGemma 2 E4B").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Health AI Developer Foundations Terms of Use").performScrollTo()
            .assertIsDisplayed()
        composeTestRule.onNodeWithText("$HAI_DEF_NOTICE. $HEALTH_NOTICE").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun licensesSheetExcludesMedGemmaByDefault() {
        composeTestRule.setContent {
            GemmaVoiceTheme {
                LicensesSheet()
            }
        }

        composeTestRule.onNodeWithText("MedGemma 2 E4B").assertDoesNotExist()
    }

    @Test
    fun theLimitsSheetDisplaysTheHealthNotice() {
        composeTestRule.setContent {
            GemmaVoiceTheme {
                LimitsSheet(
                    requiresAcknowledgement = false,
                    lines = limitsSheetLines(includeHealthNotice = true)
                )
            }
        }

        composeTestRule.onNodeWithText(HEALTH_NOTICE).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun limitsSheetExcludesHealthNoticeByDefault() {
        composeTestRule.setContent {
            GemmaVoiceTheme {
                LimitsSheet(requiresAcknowledgement = false)
            }
        }

        composeTestRule.onNodeWithText(HEALTH_NOTICE).assertDoesNotExist()
    }

    @Test
    fun missingSideloadMedGemmaShowsAdbPushPathAndNoDownloadButton() {
        val path = "/sdcard/Android/data/app.offwire.console/files/models/medgemma-2-e4b-it.litertlm"
        val state = ChatState(
            models = Models.ALL_LANGUAGE_MODELS,
            modelId = Models.MEDGEMMA_2_E4B.id,
            modelName = Models.MEDGEMMA_2_E4B.displayName,
            modelStatus = ModelStatus.Missing,
            missingSideload = MissingSideload(path, Models.MEDGEMMA_2_E4B.sizeBytes),
            modelUsesHaiDefTerms = true
        )
        composeTestRule.setContent {
            GemmaVoiceTheme {
                SetupScreen(state = state, onIntent = {}, onBack = {})
            }
        }

        composeTestRule.onNodeWithText("4.7 GB, sideload via adb").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Sideload required. Not downloaded in-app.")
            .performScrollTo()
            .assertIsDisplayed()
        composeTestRule.onNodeWithTag("sideload-instructions").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("4,692,606,976 bytes", substring = true)
            .performScrollTo()
            .assertIsDisplayed()
        composeTestRule.onNodeWithText("adb push medgemma-2-e4b-it.litertlm $path", substring = true)
            .performScrollTo()
            .assertIsDisplayed()
        composeTestRule.onNodeWithText(MEDGEMMA_LICENSE_NOTICE).performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("check-sideload-button").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Download").assertDoesNotExist()
    }

    @Test
    fun sideloadInstructionsUseSpecSizeBytes() {
        val path = "/models/custom.litertlm"
        val state = ChatState(
            models = Models.ALL_LANGUAGE_MODELS,
            modelId = Models.MEDGEMMA_2_E4B.id,
            modelName = Models.MEDGEMMA_2_E4B.displayName,
            modelStatus = ModelStatus.Missing,
            missingSideload = MissingSideload(path, 1_234_567L),
            modelUsesHaiDefTerms = true
        )
        composeTestRule.setContent {
            GemmaVoiceTheme {
                SetupScreen(state = state, onIntent = {}, onBack = {})
            }
        }

        composeTestRule.onNodeWithText("Push custom.litertlm (1,234,567 bytes) with:\nadb push custom.litertlm $path")
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun presentSideloadMedGemmaWithMissingVoiceShowsDownloadButton() {
        val intents = mutableListOf<ChatIntent>()
        val state = ChatState(
            models = Models.ALL_LANGUAGE_MODELS,
            modelId = Models.MEDGEMMA_2_E4B.id,
            modelName = Models.MEDGEMMA_2_E4B.displayName,
            modelStatus = ModelStatus.Missing,
            missingSideload = null,
            modelUsesHaiDefTerms = true
        )
        composeTestRule.setContent {
            GemmaVoiceTheme {
                SetupScreen(state = state, onIntent = intents::add, onBack = {})
            }
        }

        composeTestRule.onNodeWithText("Not downloaded yet").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("sideload-instructions").assertDoesNotExist()
        composeTestRule.onNodeWithTag("check-sideload-button").assertDoesNotExist()
        composeTestRule.onNodeWithText(MEDGEMMA_LICENSE_NOTICE).performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Download").performScrollTo().assertIsDisplayed().performClick()
        assertEquals(listOf<ChatIntent>(ChatIntent.DownloadModel), intents)
    }

    @Test
    fun atTheLargestFontAgreeWaitsUntilASwipeHasShownTheDisclaimer() {
        val agreed = mutableListOf<Boolean>()
        composeTestRule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = LARGEST_FONT_SCALE)) {
                GemmaVoiceTheme {
                    ModelTermsDialog(
                        model = Models.MEDGEMMA_2_E4B,
                        terms = checkNotNull(Models.MEDGEMMA_2_E4B.terms),
                        onAgree = { agreed += true },
                        onDecline = {}
                    )
                }
            }
        }

        composeTestRule.onNodeWithTag("model-terms-disclaimer").assertIsNotDisplayed()
        composeTestRule.onNodeWithTag("model-terms-agree").assertIsDisplayed().assertIsNotEnabled().performClick()
        assertEquals(emptyList(), agreed)

        repeat(MAX_SCROLL_SWIPES) {
            composeTestRule.onNodeWithTag("model-terms-body").performTouchInput { swipeUp() }
        }

        composeTestRule.onNodeWithTag("model-terms-disclaimer").assertIsDisplayed()
        composeTestRule.onNodeWithTag("model-terms-link").assertIsDisplayed()
        composeTestRule.onNodeWithTag("model-terms-agree").assertIsEnabled().performClick()
        assertEquals(listOf(true), agreed)
    }
}

private const val LARGEST_FONT_SCALE = 2f
private const val MAX_SCROLL_SWIPES = 6
