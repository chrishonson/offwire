package com.chrishonson.gemmavoice.security

/**
 * Wraps a Hugging Face access token so it is never accidentally leaked in logs or `toString()` output.
 */
class SecretToken(raw: String) {
    private val value: String = raw.trim()

    init {
        require(value.isNotEmpty()) { "Token must not be blank" }
    }

    fun value(): String = value

    override fun toString(): String = "SecretToken(***)"

    override fun equals(other: Any?): Boolean =
        this === other || (other is SecretToken && value == other.value)

    override fun hashCode(): Int = value.hashCode()
}

interface HfTokenStore {
    fun hasToken(): Boolean
    fun load(): SecretToken?
    fun save(token: SecretToken)
    fun remove()
}

class InMemoryHfTokenStore(
    initial: SecretToken? = null
) : HfTokenStore {
    private var token: SecretToken? = initial

    override fun hasToken(): Boolean = token != null

    override fun load(): SecretToken? = token

    override fun save(token: SecretToken) {
        this.token = token
    }

    override fun remove() {
        token = null
    }

    override fun toString(): String = "InMemoryHfTokenStore(hasToken=${hasToken()})"
}
