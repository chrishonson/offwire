package com.chrishonson.gemmavoice.limits

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LicenseNoticesTest {

    @Test
    fun modelLicenseNoticeMatchesExactRequiredString() {
        assertEquals(
            "Gemma 4 models are licensed under Apache 2.0. Offwire is not affiliated with Google.",
            MODEL_LICENSE_NOTICE
        )
    }

    @Test
    fun apacheLicenseUrlIsExpected() {
        assertEquals("https://www.apache.org/licenses/LICENSE-2.0", APACHE_LICENSE_URL)
    }

    @Test
    fun gemmaEntryIsApache() {
        val gemma = LICENSE_NOTICES.first { it.name.startsWith("Gemma 4") }
        assertEquals("Apache License 2.0", gemma.license)
        assertEquals(APACHE_LICENSE_URL, gemma.url)
    }

    @Test
    fun medGemmaEntryCarriesTheHaiDefTermsNoticeAndHealthNotice() {
        val med = LICENSE_NOTICES.first { it.name == "MedGemma 2 E4B" }
        assertEquals("Health AI Developer Foundations Terms of Use", med.license)
        assertEquals("https://developers.google.com/health-ai-developer-foundations/terms", med.url)
        val notice = checkNotNull(med.notice)
        assertTrue(
            notice.startsWith(
                "HAI-DEF is provided under and subject to the Health AI Developer Foundations Terms of Use " +
                    "found at https://developers.google.com/health-ai-developer-foundations/terms"
            )
        )
        assertTrue(notice.contains(HEALTH_NOTICE))
        assertTrue(HEALTH_NOTICE.contains("not medical advice"))
    }

    @Test
    fun everyHaiDefLineComesFromTheSameConstants() {
        val terms = HAI_DEF_TERMS
        assertEquals(HAI_DEF_NOTICE, terms.notice)
        assertEquals(HEALTH_NOTICE, terms.disclaimer)
        assertEquals(HAI_DEF_TERMS_URL, terms.url)
        assertEquals(
            "MedGemma is governed by the Google Health AI Developer Foundations Terms of Use. $HEALTH_NOTICE " +
                "Offwire is not affiliated with Google.",
            MEDGEMMA_LICENSE_NOTICE
        )
        assertTrue(MEDGEMMA_LICENSE_NOTICE.contains("not intended for clinical or medical diagnosis"))
        assertEquals("$HAI_DEF_NOTICE. $HEALTH_NOTICE", LICENSE_NOTICES.first { it.name == "MedGemma 2 E4B" }.notice)
    }
}
