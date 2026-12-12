package com.chrishonson.gemmavoice.model

import kotlin.time.Clock
import kotlin.time.ExperimentalTime

/** The user's recorded agreement to [ModelTerms.version], at [acceptedAtEpochMs]. */
data class TermsAgreement(
    val accepted: Boolean,
    val version: String,
    val acceptedAtEpochMs: Long
)

/** Keeps, on this device, which model terms the user agreed to. */
interface TermsAgreementStore {
    fun load(modelId: String): TermsAgreement?
    fun save(modelId: String, agreement: TermsAgreement)
}

class InMemoryTermsAgreementStore(
    private val agreements: MutableMap<String, TermsAgreement> = mutableMapOf()
) : TermsAgreementStore {
    override fun load(modelId: String): TermsAgreement? = agreements[modelId]

    override fun save(modelId: String, agreement: TermsAgreement) {
        agreements[modelId] = agreement
    }
}

@OptIn(ExperimentalTime::class)
fun epochMillisNow(): Long = Clock.System.now().toEpochMilliseconds()
