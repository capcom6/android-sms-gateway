package me.capcom.smsgateway.modules.localserver

import io.ktor.server.engine.ApplicationEngineEnvironmentBuilder
import io.ktor.server.engine.connector
import io.ktor.server.engine.sslConnector
import me.capcom.smsgateway.modules.localserver.tls.CertificateStore
import me.capcom.smsgateway.modules.localserver.tls.ServerCertificate

/**
 * Adds the only connector of the local server: TLS if [https] is set, plain HTTP
 * otherwise. There is no fallback: a [certificate] failure is thrown to the
 * caller before anything listens.
 */
fun ApplicationEngineEnvironmentBuilder.serverConnector(
    port: Int,
    https: Boolean,
    certificate: () -> ServerCertificate,
) {
    if (!https) {
        connector {
            this.port = port
        }
        return
    }

    val keyStore = certificate().keyStore
    sslConnector(
        keyStore = keyStore,
        keyAlias = CertificateStore.ALIAS,
        keyStorePassword = { CertificateStore.PASSWORD.toCharArray() },
        privateKeyPassword = { CertificateStore.PASSWORD.toCharArray() },
    ) {
        this.port = port
    }
}
