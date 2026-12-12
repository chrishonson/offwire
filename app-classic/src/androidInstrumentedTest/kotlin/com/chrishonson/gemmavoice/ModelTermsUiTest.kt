package com.chrishonson.gemmavoice

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.chrishonson.gemmavoice.chat.ChatIntent
import com.chrishonson.gemmavoice.chat.ChatState
import com.chrishonson.gemmavoice.limits.HAI_DEF_NOTICE
import com.chrishonson.gemmavoice.limits.HEALTH_NOTICE
import com.chrishonson.gemmavoice.model.Models
import com.chrishonson.gemmavoice.settings.SettingsScreen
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
                SettingsScreen(state = state, onIntent = intents::add, onBack = {})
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

        composeTestRule.onNodeWithTag("model-terms-agree").performClick()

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
                SettingsScreen(state = ChatState(), onIntent = {}, onBack = {})
            }
        }

        composeTestRule.onNodeWithTag("model-terms-dialog").assertDoesNotExist()
    }

    @Test
    fun theLicenseScreenListsMedGemmaWithItsTermsAndHealthNotice() {
        composeTestRule.setContent {
            GemmaVoiceTheme {
                LicensesSheet()
            }
        }

        composeTestRule.onNodeWithText("MedGemma 2 E4B").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Health AI Developer Foundations Terms of Use").performScrollTo()
            .assertIsDisplayed()
        composeTestRule.onNodeWithText("$HAI_DEF_NOTICE. $HEALTH_NOTICE").performScrollTo().assertIsDisplayed()
    }
}
