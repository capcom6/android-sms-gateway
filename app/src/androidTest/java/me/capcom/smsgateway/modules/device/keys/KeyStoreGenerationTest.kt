package me.capcom.smsgateway.modules.device.keys

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

@RunWith(AndroidJUnit4::class)
class KeyStoreGenerationTest : KoinComponent {
    private val keyStore by inject<KeyStore>()

    @Test
    fun generatedKeyCanBeLoaded() {
        val alias = "diag_${System.currentTimeMillis()}"
        keyStore.generateKeyPair(alias)
        assertNotNull(keyStore.getPrivateKey(alias))
    }
}
