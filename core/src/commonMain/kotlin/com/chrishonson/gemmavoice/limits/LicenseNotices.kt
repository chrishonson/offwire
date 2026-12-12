package com.chrishonson.gemmavoice.limits

import com.chrishonson.gemmavoice.model.ModelTerms

// Shown with Gemma 4 models only. MedGemma shows its own HAI-DEF notice (ModelLicenseNotice, gated).
const val MODEL_LICENSE_NOTICE = "Gemma 4 models are licensed under Apache 2.0. Offwire is not affiliated with Google."
const val APACHE_LICENSE_URL = "https://www.apache.org/licenses/LICENSE-2.0"

const val HAI_DEF_TERMS_URL = "https://developers.google.com/health-ai-developer-foundations/terms"

/** The notice the HAI-DEF terms (section 3.1) require with every distribution. */
const val HAI_DEF_NOTICE =
    "HAI-DEF is provided under and subject to the Health AI Developer Foundations Terms of Use found at " +
        HAI_DEF_TERMS_URL

const val HEALTH_NOTICE =
    "MedGemma is not medical advice and not a medical device. Do not use it to diagnose, treat or make care " +
        "decisions. Its answers can be wrong: check any health information with a clinician."

/** The "Last modified" date on the terms page. A new date asks every user to agree again. */
val HAI_DEF_TERMS = ModelTerms(
    version = "2024-11-15",
    title = "Health AI Developer Foundations Terms",
    url = HAI_DEF_TERMS_URL,
    summary = "MedGemma is Google's health model, offered under the Health AI Developer Foundations Terms of " +
        "Use and its Prohibited Use Policy, not Apache 2.0. To download and use it you agree to those terms. " +
        "They bar unlicensed medical practice and automated decisions about anyone's health, and make you " +
        "responsible for how you use its answers. Offwire is not affiliated with Google.",
    notice = HAI_DEF_NOTICE,
    disclaimer = HEALTH_NOTICE
)

data class LicenseNotice(
    val name: String,
    val license: String,
    val url: String? = null,
    /** Text the license requires to be shown with the entry. */
    val notice: String? = null
)

val LICENSE_NOTICES: List<LicenseNotice> = listOf(
    LicenseNotice(
        name = "Gemma 4 E2B and E4B",
        license = "Apache License 2.0",
        url = APACHE_LICENSE_URL
    ),
    LicenseNotice(
        name = "MedGemma 2 E4B",
        license = "Health AI Developer Foundations Terms of Use",
        url = HAI_DEF_TERMS_URL,
        notice = "$HAI_DEF_NOTICE. $HEALTH_NOTICE"
    ),
    LicenseNotice(
        name = "LiteRT-LM",
        license = "Apache License 2.0",
        url = APACHE_LICENSE_URL
    ),
    LicenseNotice(
        name = "Silero VAD",
        license = "MIT License",
        url = "https://github.com/snakers4/silero-vad/blob/master/LICENSE"
    ),
    LicenseNotice(
        name = "ONNX Runtime",
        license = "MIT License",
        url = "https://github.com/microsoft/onnxruntime/blob/main/LICENSE"
    ),
    LicenseNotice(
        name = "NVIDIA Parakeet TDT 110M (English, int8)",
        license = "CC-BY-4.0",
        url = "https://creativecommons.org/licenses/by/4.0/"
    ),
    LicenseNotice(
        name = "sherpa-onnx",
        license = "Apache License 2.0",
        url = "https://github.com/k2-fsa/sherpa-onnx/blob/master/LICENSE"
    ),
    LicenseNotice(
        name = "Pocket TTS",
        license = "CC-BY-4.0",
        url = "https://creativecommons.org/licenses/by/4.0/"
    ),
    LicenseNotice(
        name = "Voice conditioning",
        license = "CC0-1.0",
        url = "https://creativecommons.org/publicdomain/zero/1.0/"
    ),
    LicenseNotice(
        name = "Apache Commons Compress",
        license = "Apache License 2.0",
        url = APACHE_LICENSE_URL
    ),
    LicenseNotice(
        name = "all-MiniLM-L6-v2",
        license = "Apache License 2.0",
        url = APACHE_LICENSE_URL
    ),
    LicenseNotice(
        name = "Antonio",
        license = "SIL Open Font License 1.1",
        url = "https://openfontlicense.org"
    )
)
