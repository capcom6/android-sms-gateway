package me.capcom.smsgateway.modules.localserver

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.ktor.server.application.call
import io.ktor.server.engine.ApplicationEngine
import io.ktor.server.engine.applicationEngineEnvironment
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import kotlinx.coroutines.runBlocking
import me.capcom.smsgateway.modules.localserver.tls.CertificateStore
import me.capcom.smsgateway.modules.localserver.tls.CertificateStoreException
import me.capcom.smsgateway.modules.localserver.tls.ServerCertificate
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.TlsVersion
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.net.ServerSocket
import java.net.UnknownServiceException
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.util.UUID
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * Serves TLS with the classes of the app: Ktor Netty, the connector of the local
 * server and the certificate generated on the device.
 */
@RunWith(AndroidJUnit4::class)
class LocalServerEcTlsTest {
    private lateinit var directory: File

    @Before
    fun createDirectory() {
        // never the directory of the app: its certificate must not be touched
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        directory = File(cache, "tls-test-${UUID.randomUUID()}")
        assertTrue(directory.mkdirs())
    }

    @After
    fun deleteDirectory() {
        directory.deleteRecursively()
    }

    @Test
    fun servesHttpsOnly() {
        val certificate = store().loadOrCreate()

        withServer(certificate) { client, port ->
            client.newCall(Request.Builder().url("https://$HOST:$port/").build())
                .execute()
                .use { response ->
                    assertEquals(200, response.code)
                    assertEquals(BODY, response.body?.string())
                    val handshake = response.handshake
                    assertNotNull(handshake)
                    Log.i(TAG, "TLS ${handshake?.tlsVersion?.javaName} ${handshake?.cipherSuite}")
                    // TLS 1.3 needs API 29+, older versions negotiate TLS 1.2
                    assertTrue(handshake?.tlsVersion in setOf(TlsVersion.TLS_1_2, TlsVersion.TLS_1_3))
                }

            val error = runCatching {
                client.newCall(Request.Builder().url("http://$HOST:$port/").build())
                    .execute()
                    .close()
            }.exceptionOrNull()
            Log.i(TAG, "Plain HTTP on TLS port: $error")
            assertNotNull("Plain HTTP request must fail", error)
            assertTrue(error is IOException)
            // the failure must come from the server, not from the cleartext policy
            assertFalse(error is UnknownServiceException)
        }
    }

    @Test
    fun keepsCertificateWhenStoreIsReopened() {
        val created = store().loadOrCreate()
        val reopened = store().loadOrCreate()

        assertEquals(created.fingerprint, reopened.fingerprint)
        // the client trusts the first certificate, the server uses the reread key
        withServer(reopened, trusted = created.certificate) { client, port ->
            client.newCall(Request.Builder().url("https://$HOST:$port/").build())
                .execute()
                .use { assertEquals(BODY, it.body?.string()) }
        }
    }

    @Test
    fun doesNotStartWithUnreadableCertificate() {
        val file = File(directory, "localserver.p12")
        val content = "not a key store".toByteArray()
        file.writeBytes(content)
        val port = ServerSocket(0).use { it.localPort }

        val error = runCatching {
            createServer(port, store()::loadOrCreate).start(wait = false).stop(500, 2000)
        }.exceptionOrNull()

        assertTrue("Unexpected result: $error", error is CertificateStoreException)
        // fails if anything listens on the port
        ServerSocket(port).close()
        assertArrayEquals(content, file.readBytes())
    }

    private fun store() = CertificateStore(directory, addresses = { emptyList() })

    private fun createServer(port: Int, certificate: () -> ServerCertificate): ApplicationEngine =
        embeddedServer(Netty, applicationEngineEnvironment {
            serverConnector(port, https = true, certificate = certificate)
            module {
                routing {
                    get("/") { call.respondText(BODY) }
                }
            }
        })

    private fun withServer(
        certificate: ServerCertificate,
        trusted: X509Certificate = certificate.certificate,
        block: (OkHttpClient, Int) -> Unit,
    ) {
        val server = createServer(0) { certificate }
        val client = clientTrusting(trusted)
        server.start(wait = false)
        try {
            block(client, runBlocking { server.resolvedConnectors() }.first().port)
        } finally {
            // close the keep-alive connection first: stopping Netty with an open one
            // throws RejectedExecutionException on the event loop and kills the process
            client.connectionPool.evictAll()
            server.stop(500, 2000)
        }
    }

    private fun clientTrusting(certificate: X509Certificate): OkHttpClient {
        val trustStore = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setCertificateEntry(CertificateStore.ALIAS, certificate)
        }
        val trustManager = TrustManagerFactory
            .getInstance(TrustManagerFactory.getDefaultAlgorithm())
            .apply { init(trustStore) }
            .trustManagers
            .filterIsInstance<X509TrustManager>()
            .first()
        val sslContext = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf(trustManager), null)
        }

        // default hostname verifier: the certificate SAN must match the host
        return OkHttpClient.Builder()
            .sslSocketFactory(sslContext.socketFactory, trustManager)
            .build()
    }

    private companion object {
        const val TAG = "LocalServerEcTlsTest"
        const val HOST = "127.0.0.1"
        const val BODY = "pong"
    }
}
