package com.chrishonson.gemmavoice.model

import android.content.Context

private const val PREFS_NAME = "model_terms"
private const val KEY_ACCEPTED = "accepted_"
private const val KEY_VERSION = "version_"
private const val KEY_ACCEPTED_AT = "accepted_at_"

class AndroidTermsAgreementStore(context: Context) : TermsAgreementStore {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun load(modelId: String): TermsAgreement? {
        val version = prefs.getString(KEY_VERSION + modelId, null) ?: return null
        return TermsAgreement(
            accepted = prefs.getBoolean(KEY_ACCEPTED + modelId, false),
            version = version,
            acceptedAtEpochMs = prefs.getLong(KEY_ACCEPTED_AT + modelId, 0L)
        )
    }

    override fun save(modelId: String, agreement: TermsAgreement) {
        prefs.edit()
            .putBoolean(KEY_ACCEPTED + modelId, agreement.accepted)
            .putString(KEY_VERSION + modelId, agreement.version)
            .putLong(KEY_ACCEPTED_AT + modelId, agreement.acceptedAtEpochMs)
            .apply()
    }
}
