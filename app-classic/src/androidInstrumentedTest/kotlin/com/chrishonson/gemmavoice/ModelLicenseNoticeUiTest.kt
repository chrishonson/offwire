package com.chrishonson.gemmavoice

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.chrishonson.gemmavoice.chat.ModelLicenseNotice
import com.chrishonson.gemmavoice.limits.MODEL_LICENSE_NOTICE
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ModelLicenseNoticeUiTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun showsApacheNoticeWithoutGemmaTerms() {
        composeTestRule.setContent { ModelLicenseNotice() }

        composeTestRule.onNodeWithTag("model-license-notice").assertIsDisplayed()
        composeTestRule
            .onNodeWithText(MODEL_LICENSE_NOTICE)
            .assertIsDisplayed()
        composeTestRule.onNodeWithText("Apache License 2.0").assertIsDisplayed()
        composeTestRule.onNodeWithText("Terms of Use", substring = true).assertDoesNotExist()
        composeTestRule.onNodeWithText("Prohibited Use Policy").assertDoesNotExist()
    }

    @Test
    fun showsHaiDefTermsAndNotForMedicalUseForGatedModel() {
        composeTestRule.setContent { ModelLicenseNotice(gated = true) }

        composeTestRule.onNodeWithTag("model-license-notice").assertIsDisplayed()
        composeTestRule
            .onNodeWithText("Health AI Developer Foundations Terms of Use", substring = true)
            .assertIsDisplayed()
        composeTestRule
            .onNodeWithText("not intended for clinical or medical diagnosis", substring = true)
            .assertIsDisplayed()
        composeTestRule.onNodeWithText("Health AI Developer Foundations Terms").assertIsDisplayed()
        composeTestRule.onNodeWithText("Apache License 2.0").assertDoesNotExist()
    }
}
