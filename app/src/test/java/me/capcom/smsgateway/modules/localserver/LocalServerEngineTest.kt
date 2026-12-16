package me.capcom.smsgateway.modules.localserver

import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import org.junit.Test

class LocalServerEngineTest {
    @Test
    fun `netty engine constructs without NoSuchMethodError`() {
        // Construction alone runs BaseApplicationEngine.<init>, which subscribes through
        // io.ktor.events.Events — the path that broke against kotlinx-coroutines 1.9.0.
        embeddedServer(Netty, port = 0) { }
    }
}
