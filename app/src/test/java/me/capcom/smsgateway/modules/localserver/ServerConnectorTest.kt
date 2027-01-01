package me.capcom.smsgateway.modules.localserver

import io.ktor.server.application.call
import io.ktor.server.engine.ApplicationEngine
import io.ktor.server.engine.ConnectorType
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
import me.capcom.smsgateway.modules.settings.KeyValueStorage
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.lang.reflect.Type
import java.net.InetAddress
import java.net.ServerSocket
import java.security.KeyStore
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

class ServerConnectorTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun missingSettingMeansPlainHttp() {
        val emptyStorage = object : KeyValueStorage {
            override fun <T> set(key: String, value: T) = Unit
            override fun <T> get(key: String, typeOfT: Type): T? = null
            override fun remove(key: String) = Unit
        }

        assertFalse(LocalServerSettings(emptyStorage).https)
    }

    @Test
    fun httpOnlyWhenDisabled() {
        val store = store()

        withServer(https = false, certificate = store::loadOrCreate) { server, port ->
            assertEquals(listOf(ConnectorType.HTTP), server.environment.connectors.map { it.type })
            assertEquals("0.0.0.0", server.environment.connectors.single().host)
            assertEquals(BODY, get(OkHttpClient(), "http://$HOST:$port/"))
        }
        // no certificate is created as long as HTTPS is off
        assertFalse(File(folder.root, FILE_NAME).exists())
    }

    @Test
    fun httpsOnlyWhenEnabled() {
        val store = store()

        withServer(https = true, certificate = store::loadOrCreate) { server, port ->
            assertEquals(listOf(ConnectorType.HTTPS), server.environment.connectors.map { it.type })
            assertEquals("0.0.0.0", server.environment.connectors.single().host)

            // trusts this certificate only, with the default host name verification
            val client = clientTrusting(store.loadOrCreate())
            try {
                assertEquals(BODY, get(client, "https://$HOST:$port/"))
                assertThrows(IOException::class.java) { get(client, "http://$HOST:$port/") }
            } finally {
                client.connectionPool.evictAll()
            }
        }
    }

    @Test
    fun unreadableCertificateOpensNoPort() {
        File(folder.root, FILE_NAME).writeText("not a key store")
        val port = ServerSocket(0).use { it.localPort }

        assertThrows(CertificateStoreException::class.java) {
            server(port, https = true, certificate = store()::loadOrCreate)
        }

        // the port is still free
        ServerSocket(port).close()
    }

    @Test
    fun busyPortFailsOnStart() {
        val store = store()

        ServerSocket(0).use { busy ->
            val server = server(busy.localPort, https = true, certificate = store::loadOrCreate)
            try {
                assertThrows(IOException::class.java) { server.start(wait = false) }
            } finally {
                server.stop(0, 0)
            }
        }
    }

    private fun store() =
        CertificateStore(folder.root, { listOf(InetAddress.getByName(HOST)) })

    private fun server(port: Int, https: Boolean, certificate: () -> ServerCertificate) =
        embeddedServer(Netty, applicationEngineEnvironment {
            serverConnector(port, https, certificate)
            module {
                routing {
                    get("/") { call.respondText(BODY) }
                }
            }
        })

    private fun withServer(
        https: Boolean,
        certificate: () -> ServerCertificate,
        block: (ApplicationEngine, Int) -> Unit,
    ) {
        val server = server(0, https, certificate)
        server.start(wait = false)
        try {
            block(server, runBlocking { server.resolvedConnectors() }.single().port)
        } finally {
            server.stop(500, 2000)
        }
    }

    private fun get(client: OkHttpClient, url: String): String? =
        client.newCall(Request.Builder().url(url).build()).execute().use {
            assertEquals(200, it.code)
            it.body?.string()
        }

    private fun clientTrusting(certificate: ServerCertificate): OkHttpClient {
        val trustStore = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setCertificateEntry(CertificateStore.ALIAS, certificate.certificate)
        }
        val trustManager = TrustManagerFactory
            .getInstance(TrustManagerFactory.getDefaultAlgorithm())
            .apply { init(trustStore) }
            .trustManagers
            .filterIsInstance<X509TrustManager>()
            .single()
        val sslContext = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf(trustManager), null)
        }

        return OkHttpClient.Builder()
            .sslSocketFactory(sslContext.socketFactory, trustManager)
            .build()
    }

    private companion object {
        const val HOST = "127.0.0.1"
        const val BODY = "pong"
        const val FILE_NAME = "localserver.p12"
    }
}
