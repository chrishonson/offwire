package com.chrishonson.gemmavoice.security

import android.content.Context
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException

private const val HF_TOKEN_FILE_NAME = "hf-token.bin"

class EncryptedHfTokenStore internal constructor(
    private val file: File,
    private val cipher: VaultCipher
) : HfTokenStore {

    constructor(
        context: Context,
        cipher: VaultCipher = KeystoreVaultCipher(HF_TOKEN_KEY_ALIAS)
    ) : this(
        file = File((context.applicationContext ?: context).filesDir, HF_TOKEN_FILE_NAME),
        cipher = cipher
    )

    @Synchronized
    override fun hasToken(): Boolean = load() != null

    @Synchronized
    override fun load(): SecretToken? {
        if (!file.exists()) return null
        return try {
            val raw = cipher.decrypt(file.readBytes()).decodeToString()
            raw.trim().takeIf { it.isNotEmpty() }?.let(::SecretToken)
        } catch (_: GeneralSecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: IOException) {
            null
        }
    }

    @Synchronized
    override fun save(token: SecretToken) {
        file.parentFile?.mkdirs()
        val temp = File(file.parentFile, "${file.name}.tmp")
        temp.writeBytes(cipher.encrypt(token.value().encodeToByteArray()))
        check(temp.renameTo(file)) { "Could not save encrypted token" }
    }

    @Synchronized
    override fun remove() {
        val temp = File(file.parentFile, "${file.name}.tmp")
        if (temp.exists()) temp.delete()
        if (file.exists()) file.delete()
    }

    override fun toString(): String = "EncryptedHfTokenStore(hasToken=${file.exists()})"

    companion object {
        const val HF_TOKEN_KEY_ALIAS = "hf_token_key"
    }
}
