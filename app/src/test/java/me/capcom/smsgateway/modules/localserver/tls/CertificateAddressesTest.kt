package me.capcom.smsgateway.modules.localserver.tls

import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.InetAddress

class CertificateAddressesTest {
    private val certificate = listOf("127.0.0.1", "192.168.1.10")

    private fun addresses(vararg values: String) = values.map { InetAddress.getByName(it) }

    @Test
    fun presentAddressIsNotReported() {
        assertEquals(
            emptyList<String>(),
            missingAddresses(certificate, addresses("192.168.1.10"))
        )
    }

    @Test
    fun absentAddressIsReported() {
        assertEquals(
            listOf("10.0.0.5"),
            missingAddresses(certificate, addresses("192.168.1.10", "10.0.0.5"))
        )
    }

    @Test
    fun changedAddressIsReported() {
        assertEquals(
            listOf("192.168.1.11"),
            missingAddresses(certificate, addresses("192.168.1.11"))
        )
    }

    @Test
    fun noCurrentAddressReportsNothing() {
        assertEquals(emptyList<String>(), missingAddresses(certificate, emptyList()))
    }
}
