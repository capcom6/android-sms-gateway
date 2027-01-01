package me.capcom.smsgateway.modules.localserver.tls

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.InetAddress
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.Date

/** The stored file exists but cannot be used. It is never replaced automatically. */
class CertificateStoreException(message: String) : Exception(message)

/** Content of the store. Deliberately not a data class: nothing to print. */
class ServerCertificate(
    val keyStore: KeyStore,
    val certificate: X509Certificate,
) {
    /** SHA-256 of the certificate, as `AB:CD:…` */
    val fingerprint: String
        get() = MessageDigest.getInstance("SHA-256")
            .digest(certificate.encoded)
            .joinToString(":") { "%02X".format(it.toInt() and 0xFF) }

    val expiresAt: Date
        get() = certificate.notAfter

    /** IP addresses of the subject alternative name */
    val addresses: List<String>
        get() = certificate.subjectAlternativeNames
            .orEmpty()
            .filter { it[0] == SAN_IP_ADDRESS }
            .map { it[1] as String }

    private companion object {
        const val SAN_IP_ADDRESS = 7
    }
}

/**
 * Keeps the server key and certificate in a PKCS12 file of [directory], which
 * must be private to the application.
 */
class CertificateStore(
    private val directory: File,
    private val addresses: () -> List<InetAddress> = PrivateAddresses::list,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val file = File(directory, FILE_NAME)

    @Synchronized
    fun loadOrCreate(): ServerCertificate = load() ?: recreate()

    /** @return null if there is no certificate yet */
    @Synchronized
    fun load(): ServerCertificate? {
        if (!file.exists()) return null

        try {
            val keyStore = KeyStore.getInstance(TYPE)
            file.inputStream().use { keyStore.load(it, PASSWORD.toCharArray()) }
            checkNotNull(keyStore.getKey(ALIAS, PASSWORD.toCharArray()))

            return ServerCertificate(keyStore, keyStore.getCertificate(ALIAS) as X509Certificate)
        } catch (e: Exception) {
            // no cause: parser messages could quote the file content
            throw CertificateStoreException(
                "Cannot read the certificate store (${e.javaClass.simpleName})"
            )
        }
    }

    /** Creates a new key and certificate, replacing the existing ones. */
    @Synchronized
    fun recreate(): ServerCertificate {
        val created = SelfSignedCertificate.create(addresses(), clock())
        val keyStore = KeyStore.getInstance(TYPE).apply {
            load(null, null)
            setKeyEntry(
                ALIAS,
                created.privateKey,
                PASSWORD.toCharArray(),
                arrayOf(created.certificate)
            )
        }
        save(keyStore)

        return ServerCertificate(keyStore, created.certificate)
    }

    private fun save(keyStore: KeyStore) {
        directory.mkdirs()
        val temporary = File.createTempFile(FILE_NAME, ".tmp", directory)
        try {
            FileOutputStream(temporary).use {
                keyStore.store(it, PASSWORD.toCharArray())
                it.fd.sync()
            }
            if (!temporary.renameTo(file)) {
                throw IOException("Cannot replace the certificate store")
            }
        } finally {
            temporary.delete()
        }
    }

    companion object {
        const val ALIAS = "localserver"

        // constant, not a protection: the private storage is what protects the key
        const val PASSWORD = "localserver"

        private const val TYPE = "PKCS12"
        private const val FILE_NAME = "localserver.p12"
    }
}
