package me.capcom.smsgateway.modules.encryption.providers

import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.lang.reflect.InvocationTargetException
import java.security.MessageDigest
import java.security.MessageDigestSpi
import java.security.Provider
import java.security.Security
import kotlinx.coroutines.runBlocking
import me.capcom.smsgateway.modules.device.DeviceService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

@RunWith(AndroidJUnit4::class)
class RSAEncryptionProviderTest : KoinComponent {
    private val deviceService: DeviceService by inject()
    private val provider: RSAEncryptionProvider by lazy { RSAEncryptionProvider(deviceService) }

    @Test
    fun encryptDecryptRoundTrip() {
        runBlocking {
            for (plainText in listOf(
                "",
                "hello",
                "unicode: 日本語 и ελληνικά",
                "a".repeat(1000),
            )) {
                assertEquals(plainText, provider.decrypt(provider.encrypt(plainText)))
            }
        }
    }

    @Test
    fun encryptedFormatUsesCurrentKeyVersionAndRandomMaterial() {
        runBlocking {
            val key = deviceService.ensureKey()
                ?: throw AssertionError("E2E key generation failed")
            val first = provider.encrypt("payload")
            val second = provider.encrypt("payload")
            val chunks = first.split('$')

            assertEquals(5, chunks.size)
            assertEquals("v=1", chunks[0])
            assertEquals("k=${key.keyVersion}", chunks[1])
            assertEquals(256, Base64.decode(chunks[2], Base64.NO_WRAP).size)
            assertEquals(12, Base64.decode(chunks[3], Base64.NO_WRAP).size)
            assertEquals(23, Base64.decode(chunks[4], Base64.NO_WRAP).size)
            assertFalse(chunks[2].contains('\n'))
            assertFalse(chunks[2].contains('\r'))
            assertNotEquals(first, second)
        }
    }

    @Test
    fun decodeOaepDoesTheSameWorkForEveryFirstByte() {
        val sha256Source = MessageDigest.getInstance("SHA-256").provider
        val sha1Source = MessageDigest.getInstance("SHA-1").provider
        val counting = CountingDigestsProvider(sha256Source, sha1Source)
        Security.insertProviderAt(counting, 1)
        try {
            val decode = RSAEncryptionProvider::class.java.getDeclaredMethod(
                "decodeOaep",
                ByteArray::class.java,
                String::class.java,
                String::class.java,
            )
            decode.isAccessible = true

            fun digestCalls(firstByte: Int): Int {
                CountingDigestsProvider.reset()
                val em = ByteArray(2 * 32 + 2)
                em[0] = firstByte.toByte()
                try {
                    decode.invoke(provider, em, "SHA-256", "SHA-1")
                } catch (_: InvocationTargetException) {
                }
                return CountingDigestsProvider.calls
            }

            assertEquals(digestCalls(0), digestCalls(1))
        } finally {
            Security.removeProvider(COUNTING_PROVIDER_NAME)
        }
    }
}

private const val COUNTING_PROVIDER_NAME = "OaepCountingDigests"

private class CountingDigestsProvider(
    sha256Source: Provider,
    sha1Source: Provider,
) : Provider(COUNTING_PROVIDER_NAME, 1.0, "OAEP constant-work test") {
    init {
        putService(object : Service(this, "MessageDigest", "SHA-256", CountingDigest::class.java.name, null, null) {
            override fun newInstance(obj: Any?): Any = CountingDigest("SHA-256", sha256Source)
        })
        putService(object : Service(this, "MessageDigest", "SHA-1", CountingDigest::class.java.name, null, null) {
            override fun newInstance(obj: Any?): Any = CountingDigest("SHA-1", sha1Source)
        })
    }

    companion object {
        var calls = 0

        fun reset() {
            calls = 0
        }
    }
}

private class CountingDigest(
    algorithm: String,
    source: Provider,
) : MessageDigestSpi() {
    private val delegate = MessageDigest.getInstance(algorithm, source)

    override fun engineGetDigestLength(): Int = delegate.digestLength

    override fun engineUpdate(input: Byte) = delegate.update(byteArrayOf(input))

    override fun engineUpdate(input: ByteArray, offset: Int, len: Int) = delegate.update(input, offset, len)

    override fun engineDigest(): ByteArray {
        CountingDigestsProvider.calls++
        return delegate.digest()
    }

    override fun engineDigest(buf: ByteArray, offset: Int, len: Int): Int {
        CountingDigestsProvider.calls++
        val digest = delegate.digest()
        val n = minOf(digest.size, len)
        System.arraycopy(digest, 0, buf, offset, n)
        return digest.size
    }

    override fun engineReset() = delegate.reset()
}
