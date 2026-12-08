package com.chrishonson.gemmavoice.security

import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EncryptedHfTokenStoreTest {
    private lateinit var tempDir: File
    private lateinit var tokenFile: File
    private lateinit var store: EncryptedHfTokenStore

    @BeforeTest
    fun setUp() {
        tempDir = Files.createTempDirectory("hf-token-store-test").toFile()
        tokenFile = File(tempDir, "hf-token.bin")
        store = EncryptedHfTokenStore(tokenFile, AesGcmVaultCipher(AesGcmVaultCipher.generateKey()))
    }

    @AfterTest
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun setReplaceAndRemoveToken() {
        assertFalse(store.hasToken())
        assertNull(store.load())

        val firstToken = "hf_first_secret_12345"
        store.save(SecretToken(firstToken))
        assertTrue(store.hasToken())
        assertEquals(firstToken, store.load()?.value())
        assertTrue(tokenFile.exists())
        assertFalse(tokenFile.readBytes().decodeToString().contains(firstToken))

        val replacement = "hf_replaced_secret_67890"
        store.save(SecretToken(replacement))
        assertEquals(replacement, store.load()?.value())
        assertFalse(tokenFile.readBytes().decodeToString().contains(replacement))
        assertFalse(store.toString().contains(replacement))

        store.remove()
        assertFalse(store.hasToken())
        assertNull(store.load())
        assertFalse(tokenFile.exists())
    }
}
