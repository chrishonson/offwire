package com.chrishonson.gemmavoice.model

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.test.assertEquals
import kotlin.test.assertNull

@RunWith(AndroidJUnit4::class)
class AndroidTermsAgreementStoreTest {
    private val modelId = "terms-store-instrumented-test"

    @Test
    fun anAgreementSurvivesANewStoreOnTheSameDevice() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val agreement = TermsAgreement(accepted = true, version = "2024-11-15", acceptedAtEpochMs = 1_765_000_000_123L)

        AndroidTermsAgreementStore(context).save(modelId, agreement)

        assertEquals(agreement, AndroidTermsAgreementStore(context).load(modelId))
        assertNull(AndroidTermsAgreementStore(context).load("$modelId-never-agreed"))
    }
}
