package me.capcom.smsgateway.modules.localserver.tls

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress

class CertificateStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun loadDoesNotCreate() {
        assertNull(store().load())
        assertEquals(emptyList<String>(), files())
    }

    @Test
    fun createsWhenAbsentThenKeepsIt() {
        val created = store().loadOrCreate()
        val loaded = store().loadOrCreate()

        assertEquals(created.fingerprint, loaded.fingerprint)
        assertTrue(created.fingerprint.matches(Regex("([0-9A-F]{2}:){31}[0-9A-F]{2}")))
        assertEquals(created.expiresAt, loaded.expiresAt)
        assertEquals(listOf("127.0.0.1", "192.168.1.10"), loaded.addresses)
        assertNotNull(
            loaded.keyStore.getKey(
                CertificateStore.ALIAS,
                CertificateStore.PASSWORD.toCharArray()
            )
        )
        assertEquals(listOf("localserver.p12"), files())
    }

    @Test
    fun createsMissingDirectory() {
        val directory = File(folder.root, "missing")

        CertificateStore(directory, { emptyList() }).loadOrCreate()

        assertTrue(File(directory, "localserver.p12").isFile)
    }

    @Test
    fun damagedFileIsReportedAndKept() {
        val content = "not a key store".toByteArray()
        val file = File(folder.root, "localserver.p12").apply { writeBytes(content) }

        val error = assertThrows(CertificateStoreException::class.java) { store().loadOrCreate() }
        assertThrows(CertificateStoreException::class.java) { store().load() }

        assertFalse(error.message!!.contains("not a key store"))
        assertNull(error.cause)
        assertArrayEquals(content, file.readBytes())
    }

    @Test
    fun truncatedFileIsReportedAndKept() {
        store().loadOrCreate()
        val file = File(folder.root, "localserver.p12")
        val content = file.readBytes().copyOf(100)
        file.writeBytes(content)

        assertThrows(CertificateStoreException::class.java) { store().loadOrCreate() }
        assertArrayEquals(content, file.readBytes())
    }

    @Test
    fun recreateChangesTheCertificate() {
        val first = store().loadOrCreate()
        val second = store().recreate()

        assertNotEquals(first.fingerprint, second.fingerprint)
        assertEquals(second.fingerprint, store().load()!!.fingerprint)
        assertEquals(listOf("localserver.p12"), files())
    }

    @Test
    fun recreateReplacesDamagedFile() {
        File(folder.root, "localserver.p12").writeText("damaged")

        val created = store().recreate()

        assertEquals(created.fingerprint, store().load()!!.fingerprint)
    }

    private fun store() = CertificateStore(
        folder.root,
        { listOf(InetAddress.getByName("192.168.1.10")) },
    )

    private fun files() = folder.root.list()!!.toList()
}
