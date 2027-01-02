package com.chrishonson.gemmavoice.limits

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LicenseNoticesTest {

    @Test
    fun modelLicenseNoticeMatchesExactRequiredString() {
        assertEquals(
            "Runs Gemma 4, licensed under Apache 2.0. Offwire is not affiliated with Google.",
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
    fun classicLicenseNoticesExcludeMedGemma() {
        assertFalse(LICENSE_NOTICES.any { it.name.contains("MedGemma", ignoreCase = true) })
        assertEquals(LICENSE_NOTICES, licenseNotices(includeMedGemma = false))
    }

    @Test
    fun consoleLicenseNoticesIncludeMedGemmaWithHaiDefAndHealthNotice() {
        val consoleLicenses = licenseNotices(includeMedGemma = true)
        assertEquals("Gemma 4 E2B and E4B", consoleLicenses[0].name)
        val med = consoleLicenses[1]
        assertEquals("MedGemma 2 E4B", med.name)
        assertEquals(HAI_DEF_TERMS_NAME, med.license)
        assertEquals(HAI_DEF_TERMS_URL, med.url)
        assertEquals("$HAI_DEF_NOTICE. $HEALTH_NOTICE", med.notice)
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
        assertEquals(MEDGEMMA_LICENSE_ENTRY, licenseNotices(includeMedGemma = true)[1])
    }
}
