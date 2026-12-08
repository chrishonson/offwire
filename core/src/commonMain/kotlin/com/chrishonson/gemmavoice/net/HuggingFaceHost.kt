package com.chrishonson.gemmavoice.net

/**
 * Returns true only for `huggingface.co` and its subdomains.
 * Redirect targets such as `cas-bridge.xethub.hf.co` or unrelated hosts return false so bearer tokens are dropped.
 */
fun isHuggingFaceHost(host: String): Boolean {
    val normalized = host.trim().lowercase().trimEnd('.')
    return normalized == "huggingface.co" || normalized.endsWith(".huggingface.co")
}
