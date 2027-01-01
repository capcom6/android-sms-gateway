package me.capcom.smsgateway.modules.localserver.tls

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

class SelfSignedCertificateTest {
    @Test
    fun certificateIsReadableAndSelfSigned() {
        val certificate = SelfSignedCertificate.create(emptyList()).certificate

        val parsed = CertificateFactory.getInstance("X.509")
            .generateCertificate(certificate.encoded.inputStream()) as X509Certificate
        parsed.verify(parsed.publicKey)
        parsed.checkValidity()

        assertEquals(3, parsed.version)
        assertEquals("SHA256WITHECDSA", parsed.sigAlgName.uppercase(Locale.US))
        assertEquals("EC", parsed.publicKey.algorithm)
        assertEquals(1, parsed.serialNumber.signum())
        assertEquals(-1, parsed.basicConstraints)
        assertArrayEquals(certificate.encoded, parsed.encoded)
    }

    @Test
    fun serialNumbersDiffer() {
        assertNotEquals(
            SelfSignedCertificate.create(emptyList()).certificate.serialNumber,
            SelfSignedCertificate.create(emptyList()).certificate.serialNumber,
        )
    }

    @Test
    fun singleAddress() {
        assertEquals(listOf("127.0.0.1"), addressesFor(emptyList()))
    }

    @Test
    fun severalAddressesWithoutDuplicates() {
        assertEquals(
            listOf("127.0.0.1", "192.168.1.10", "10.0.0.2"),
            addressesFor(listOf("192.168.1.10", "127.0.0.1", "10.0.0.2", "192.168.1.10")),
        )
    }

    @Test
    fun longDerLengths() {
        // 6 bytes per address: one and two bytes long form lengths
        listOf(30, 100).forEach { count ->
            val addresses = (1..count).map { "10.0.0.$it" }
            assertEquals(listOf("127.0.0.1") + addresses, addressesFor(addresses))
        }
    }

    @Test
    fun datesBefore2050() {
        assertValidity("20261231120000", "20261230120000", "20311231120000", "311231120000Z")
    }

    @Test
    fun datesAcross2050() {
        assertValidity("20470615000000", "20470614000000", "20520615000000", "20520615000000Z")
    }

    @Test
    fun datesAfter2050() {
        assertValidity("20600101000000", "20591231000000", "20650101000000", "20650101000000Z")
    }

    private fun assertValidity(now: String, notBefore: String, notAfter: String, encoded: String) {
        val certificate = SelfSignedCertificate.create(emptyList(), date(now).time).certificate
        certificate.verify(certificate.publicKey)

        assertEquals(date(notBefore), certificate.notBefore)
        assertEquals(date(notAfter), certificate.notAfter)

        // UTCTime (0x17, 13 chars) or GeneralizedTime (0x18, 15 chars)
        val tag = if (encoded.length == 13) 0x17 else 0x18
        val expected = "${tag.toChar()}${encoded.length.toChar()}$encoded"
        assertTrue(String(certificate.encoded, Charsets.ISO_8859_1).contains(expected))
    }

    private fun addressesFor(addresses: List<String>): List<String> {
        val created = SelfSignedCertificate.create(addresses.map { InetAddress.getByName(it) })
        created.certificate.verify(created.certificate.publicKey)

        return created.certificate.subjectAlternativeNames.map {
            assertEquals(7, it[0])
            it[1] as String
        }
    }

    private fun date(value: String): Date = SimpleDateFormat("yyyyMMddHHmmss", Locale.US)
        .apply { timeZone = TimeZone.getTimeZone("UTC") }
        .parse(value)!!
}
