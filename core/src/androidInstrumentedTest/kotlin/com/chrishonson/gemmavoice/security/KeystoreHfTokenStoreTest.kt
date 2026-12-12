package com.chrishonson.gemmavoice.security

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.KeyStore
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(AndroidJUnit4::class)
class KeystoreHfTokenStoreTest {
    private val testAlias = "hf_token_instrumented_test_key"
    private lateinit var tokenFile: File
    private lateinit var store: EncryptedHfTokenStore

    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        tokenFile = File(context.filesDir, "hf-token-instrumented-test.bin")
        if (tokenFile.exists()) tokenFile.delete()
        store = EncryptedHfTokenStore(tokenFile, KeystoreVaultCipher(testAlias))
    }

    @After
    fun tearDown() {
        if (tokenFile.exists()) tokenFile.delete()
        runCatching {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            if (ks.containsAlias(testAlias)) ks.deleteEntry(testAlias)
        }
    }

    @Test
    fun keystoreBackedStoreEncryptsPersistsReplacesAndRemovesToken() {
        val token1 = "hf_keystore_token_alpha"
        val token2 = "hf_keystore_token_beta"

        assertFalse(store.hasToken())
        store.save(SecretToken(token1))
        assertTrue(store.hasToken())
        assertEquals(token1, store.load()?.value())
        assertFalse(tokenFile.readBytes().decodeToString().contains(token1))

        val reloadedStore = EncryptedHfTokenStore(tokenFile, KeystoreVaultCipher(testAlias))
        assertEquals(token1, reloadedStore.load()?.value())

        reloadedStore.save(SecretToken(token2))
        assertEquals(token2, store.load()?.value())
        assertFalse(store.toString().contains(token2))

        store.remove()
        assertFalse(store.hasToken())
        assertNull(store.load())
        assertFalse(tokenFile.exists())
    }
}
