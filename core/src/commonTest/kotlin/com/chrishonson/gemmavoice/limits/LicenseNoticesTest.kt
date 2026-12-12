package com.chrishonson.gemmavoice.limits

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LicenseNoticesTest {

    @Test
    fun modelLicenseNoticeMatchesExactRequiredString() {
        assertEquals(
            "Gemma 4 is licensed under Apache 2.0. MedGemma, if you choose it, is under the Health AI Developer " +
                "Foundations Terms of Use. Offwire is not affiliated with Google.",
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
}
