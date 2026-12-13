package me.capcom.smsgateway.modules.encryption.providers

import android.os.Build
import android.util.Base64
import me.capcom.smsgateway.modules.device.DeviceService
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.spec.MGF1ParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource
import javax.crypto.spec.SecretKeySpec

class RSAEncryptionProvider(
    private val deviceService: DeviceService,
) : EncryptionProvider {
    override suspend fun encrypt(plainText: String): String {
        val deviceKey = deviceService.ensureKey()
            ?: throw RuntimeException("No E2E key pair available")
        val publicKey = KeyFactory.getInstance(RSA_ALGORITHM).generatePublic(
            X509EncodedKeySpec(Base64.decode(deviceKey.publicKeyBase64, Base64.NO_WRAP)),
        )

        val random = SecureRandom()
        val aesKeyBytes = ByteArray(AES_KEY_LENGTH)
        val iv = ByteArray(GCM_IV_LENGTH)
        random.nextBytes(aesKeyBytes)
        random.nextBytes(iv)

        val rsaCipher = Cipher.getInstance(RSA_OAEP_ALGORITHM)
        rsaCipher.init(
            Cipher.ENCRYPT_MODE,
            publicKey,
            OAEPParameterSpec(
                OAEP_DIGEST,
                "MGF1",
                MGF1_DIGEST,
                PSource.PSpecified.DEFAULT,
            ),
        )
        val encryptedAesKey = rsaCipher.doFinal(aesKeyBytes)

        val aesKey = SecretKeySpec(aesKeyBytes, AES_ALGORITHM)
        val aesCipher = Cipher.getInstance(AES_GCM_ALGORITHM)
        aesCipher.init(
            Cipher.ENCRYPT_MODE,
            aesKey,
            GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv),
        )
        val ciphertext = aesCipher.doFinal(plainText.toByteArray(Charsets.UTF_8))

        return listOf(
            "v=$E2E_VERSION",
            "k=${deviceKey.keyVersion}",
            Base64.encodeToString(encryptedAesKey, Base64.NO_WRAP),
            Base64.encodeToString(iv, Base64.NO_WRAP),
            Base64.encodeToString(ciphertext, Base64.NO_WRAP),
        ).joinToString("$")
    }

    override suspend fun decrypt(encryptedText: String): String {
        val chunks = encryptedText.split('$')
        // Format: v=1$k=N$<base64(encrypted_aes_key)>$<base64(iv)>$<base64(ciphertext)>
        if (chunks.size < 5) {
            throw RuntimeException("Invalid E2E encrypted data format: expected at least 7 chunks")
        }

        val versionParam = chunks[0]
        val version = versionParam.removePrefix("v=")
        if (version != E2E_VERSION) {
            throw RuntimeException("Unsupported E2E version: $version")
        }

        val keyVersionParam = chunks[1]
        val keyVersion = keyVersionParam.removePrefix("k=").toIntOrNull()
            ?: throw RuntimeException("Invalid E2E key version: $keyVersionParam")

        val encryptedAesKey = Base64.decode(chunks[2], Base64.DEFAULT)
        val iv = Base64.decode(chunks[3], Base64.DEFAULT)
        val ciphertext = Base64.decode(chunks[4], Base64.DEFAULT)

        // 1. Decrypt AES key with RSA private key (using specific key version)
        val privateKey = deviceService.getPrivateKey(keyVersion)
            ?: throw RuntimeException("No E2E private key available for version $keyVersion")

        val aesKeyBytes = decryptAesKey(privateKey, encryptedAesKey)

        // 2. Decrypt payload with AES-GCM
        val aesKey = SecretKeySpec(aesKeyBytes, "AES")
        val gcmSpec = GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv)
        val aesCipher = Cipher.getInstance(AES_GCM_ALGORITHM)
        aesCipher.init(Cipher.DECRYPT_MODE, aesKey, gcmSpec)
        val decryptedBytes = aesCipher.doFinal(ciphertext)

        return String(decryptedBytes)
    }

    private fun decryptAesKey(privateKey: PrivateKey, encryptedAesKey: ByteArray): ByteArray {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            val rawCipher = Cipher.getInstance(RSA_RAW_ALGORITHM)
            rawCipher.init(Cipher.DECRYPT_MODE, privateKey)
            return decodeOaep(rawCipher.doFinal(encryptedAesKey), OAEP_DIGEST, MGF1_DIGEST_NAME)
        }

        val rsaCipher = Cipher.getInstance(RSA_OAEP_ALGORITHM)
        rsaCipher.init(
            Cipher.DECRYPT_MODE,
            privateKey,
            OAEPParameterSpec(
                OAEP_DIGEST,
                "MGF1",
                MGF1_DIGEST,
                PSource.PSpecified.DEFAULT,
            ),
        )
        return rsaCipher.doFinal(encryptedAesKey)
    }

    private fun decodeOaep(em: ByteArray, digestAlg: String, mgfDigestAlg: String): ByteArray {
        val hLen = MessageDigest.getInstance(digestAlg).digestLength
        if (em.size < 2 * hLen + 2) {
            throw RuntimeException("Invalid OAEP padding")
        }

        val maskedSeed = em.copyOfRange(1, 1 + hLen)
        val maskedDb = em.copyOfRange(1 + hLen, em.size)
        val seed = xor(maskedSeed, mgf1(maskedDb, hLen, mgfDigestAlg))
        val db = xor(maskedDb, mgf1(seed, maskedDb.size, mgfDigestAlg))
        val lHash = MessageDigest.getInstance(digestAlg).digest(ByteArray(0))

        var bad = em[0].toInt()
        for (i in 0 until hLen) bad = bad or (db[i].toInt() xor lHash[i].toInt())
        var delimiter = 0
        var found = false
        for (i in hLen until db.size) {
            val b = db[i].toInt()
            if (!found) {
                if (b == 1) {
                    delimiter = i
                    found = true
                } else if (b != 0) {
                    bad = bad or 1
                }
            }
        }
        if (!found) bad = bad or 1
        if (bad != 0) {
            throw RuntimeException("Invalid OAEP padding")
        }
        return db.copyOfRange(delimiter + 1, db.size)
    }

    private fun mgf1(seed: ByteArray, length: Int, digestAlg: String): ByteArray {
        val out = ByteArray(length)
        val md = MessageDigest.getInstance(digestAlg)
        var counter = 0
        var pos = 0
        while (pos < length) {
            md.reset()
            md.update(seed)
            md.update(
                byteArrayOf(
                    (counter ushr 24).toByte(),
                    (counter ushr 16).toByte(),
                    (counter ushr 8).toByte(),
                    counter.toByte(),
                ),
            )
            val digest = md.digest()
            val n = minOf(digest.size, length - pos)
            System.arraycopy(digest, 0, out, pos, n)
            pos += n
            counter++
        }
        return out
    }

    private fun xor(a: ByteArray, b: ByteArray): ByteArray {
        require(a.size == b.size) { "Mismatched lengths" }
        return ByteArray(a.size) { (a[it].toInt() xor b[it].toInt()).toByte() }
    }

    companion object {
        private const val E2E_VERSION = "1"
        private const val GCM_TAG_LENGTH_BITS = 128
        private const val GCM_IV_LENGTH = 12
        private const val AES_KEY_LENGTH = 32
        private const val RSA_ALGORITHM = "RSA"
        private const val AES_ALGORITHM = "AES"
        private const val RSA_OAEP_ALGORITHM = "RSA/ECB/OAEPWithSHA-256AndMGF1Padding"
        private const val RSA_RAW_ALGORITHM = "RSA/ECB/NoPadding"
        private const val AES_GCM_ALGORITHM = "AES/GCM/NoPadding"

        /**
         * MGF1 is deliberately SHA-1, not SHA-256, on every API level.
         *
         * Android Keystore authorizes only SHA-1 for MGF1 unless the key is generated
         * with [android.security.keystore.KeyGenParameterSpec.Builder.setMgf1Digests],
         * which is API 35+ only. Requesting MGF1-SHA-256 against a Keystore-backed key
         * therefore fails on both sides of that boundary: below API 35 the provider
         * rejects it with `InvalidAlgorithmParameterException: Unsupported MGF1 digest:
         * SHA-256. Only SHA-1 supported`, and on API 35+ Keystore2 rejects it with
         * `KeyStoreException: INCOMPATIBLE_MGF_DIGEST`. The OAEP digest itself stays
         * SHA-256. Any change here must keep encrypt and decrypt on the same constant.
         */
        private const val OAEP_DIGEST = "SHA-256"
        private const val MGF1_DIGEST_NAME = "SHA-1"
        private val MGF1_DIGEST = MGF1ParameterSpec(MGF1_DIGEST_NAME)
    }
}
