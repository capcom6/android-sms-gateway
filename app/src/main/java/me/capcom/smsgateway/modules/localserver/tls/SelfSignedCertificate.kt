package me.capcom.smsgateway.modules.localserver.tls

import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.net.InetAddress
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.GregorianCalendar
import java.util.Locale
import java.util.TimeZone

/**
 * EC P-256 key with its self-signed server certificate. The DER writer covers
 * only what this certificate needs, to avoid an extra dependency.
 */
class SelfSignedCertificate private constructor(
    val privateKey: PrivateKey,
    val certificate: X509Certificate,
) {
    companion object {
        private const val VALIDITY_YEARS = 5
        private const val DAY_MILLIS = 24 * 60 * 60 * 1000L

        private const val ECDSA_WITH_SHA256 = "2A8648CE3D040302"
        private const val COMMON_NAME = "550403"
        private const val SUBJECT_KEY_IDENTIFIER = "551D0E"
        private const val KEY_USAGE = "551D0F"
        private const val SUBJECT_ALT_NAME = "551D11"
        private const val BASIC_CONSTRAINTS = "551D13"
        private const val AUTHORITY_KEY_IDENTIFIER = "551D23"
        private const val EXTENDED_KEY_USAGE = "551D25"
        private const val SERVER_AUTH = "2B06010505070301"

        /**
         * @param addresses IP addresses of the server, 127.0.0.1 is always added
         * @param now current time in milliseconds
         */
        fun create(
            addresses: List<InetAddress>,
            now: Long = System.currentTimeMillis(),
        ): SelfSignedCertificate {
            val keyPair = KeyPairGenerator.getInstance("EC")
                .apply { initialize(ECGenParameterSpec("secp256r1")) }
                .generateKeyPair()

            return SelfSignedCertificate(keyPair.private, sign(keyPair, addresses, now))
        }

        private fun sign(
            keyPair: KeyPair,
            addresses: List<InetAddress>,
            now: Long,
        ): X509Certificate {
            val algorithm = seq(oid(ECDSA_WITH_SHA256))
            val name = seq(tlv(0x31, seq(oid(COMMON_NAME), tlv(0x0C, "SMSGate".toByteArray()))))
            val notAfter = GregorianCalendar(TimeZone.getTimeZone("UTC"), Locale.US).apply {
                timeInMillis = now
                add(Calendar.YEAR, VALIDITY_YEARS)
            }.timeInMillis
            // positive, at most 20 bytes
            val serial = BigInteger(158, SecureRandom()).setBit(158)

            val tbs = seq(
                tlv(0xA0, integer(BigInteger.valueOf(2))),
                integer(serial),
                algorithm,
                name,
                seq(time(now - DAY_MILLIS), time(notAfter)),
                name,
                keyPair.public.encoded,
                tlv(0xA3, extensions(keyPair.public, addresses)),
            )
            val signature = Signature.getInstance("SHA256withECDSA").run {
                initSign(keyPair.private)
                update(tbs)
                sign()
            }
            val der = seq(tbs, algorithm, bitString(0, signature))

            return CertificateFactory.getInstance("X.509")
                .generateCertificate(der.inputStream()) as X509Certificate
        }

        private fun extensions(publicKey: PublicKey, addresses: List<InetAddress>): ByteArray {
            val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
            val names = (listOf(loopback) + addresses)
                .distinct()
                .map { tlv(0x87, it.address) }
            val keyId = MessageDigest.getInstance("SHA-1").digest(publicKey.encoded)

            return seq(
                // not a CA: the key must not be able to issue other certificates
                extension(BASIC_CONSTRAINTS, seq(), critical = true),
                // digitalSignature
                extension(KEY_USAGE, bitString(7, byteArrayOf(0x80.toByte())), critical = true),
                extension(EXTENDED_KEY_USAGE, seq(oid(SERVER_AUTH))),
                extension(SUBJECT_KEY_IDENTIFIER, octetString(keyId)),
                extension(AUTHORITY_KEY_IDENTIFIER, seq(tlv(0x80, keyId))),
                extension(SUBJECT_ALT_NAME, seq(*names.toTypedArray())),
            )
        }

        private fun extension(id: String, value: ByteArray, critical: Boolean = false): ByteArray {
            val flag = if (critical) tlv(0x01, byteArrayOf(0xFF.toByte())) else ByteArray(0)
            return seq(oid(id), flag, octetString(value))
        }

        private fun tlv(tag: Int, content: ByteArray): ByteArray = ByteArrayOutputStream().apply {
            write(tag)
            if (content.size < 0x80) {
                write(content.size)
            } else {
                val length = BigInteger.valueOf(content.size.toLong()).toByteArray()
                    .dropWhile { it == 0.toByte() }.toByteArray()
                write(0x80 or length.size)
                write(length)
            }
            write(content)
        }.toByteArray()

        private fun seq(vararg parts: ByteArray) =
            tlv(0x30, parts.fold(ByteArray(0)) { a, b -> a + b })

        private fun integer(value: BigInteger) = tlv(0x02, value.toByteArray())

        private fun bitString(unusedBits: Int, value: ByteArray) =
            tlv(0x03, byteArrayOf(unusedBits.toByte()) + value)

        private fun octetString(value: ByteArray) = tlv(0x04, value)

        private fun oid(hex: String) =
            tlv(0x06, hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray())

        // RFC 5280: UTCTime up to 2049, GeneralizedTime from 2050
        private fun time(millis: Long): ByteArray {
            val utc = TimeZone.getTimeZone("UTC")
            val year = GregorianCalendar(utc, Locale.US)
                .apply { timeInMillis = millis }
                .get(Calendar.YEAR)
            val isUtcTime = year < 2050
            val format = SimpleDateFormat(
                if (isUtcTime) "yyMMddHHmmss'Z'" else "yyyyMMddHHmmss'Z'",
                Locale.US,
            ).apply { timeZone = utc }

            return tlv(if (isUtcTime) 0x17 else 0x18, format.format(Date(millis)).toByteArray())
        }
    }
}
