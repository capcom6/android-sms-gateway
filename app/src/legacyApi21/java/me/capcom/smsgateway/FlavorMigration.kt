package me.capcom.smsgateway

import me.capcom.smsgateway.modules.gateway.GatewaySettings
import me.capcom.smsgateway.modules.gateway.PUSH_TOKEN_TYPE_FID
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

object FlavorMigration : KoinComponent {
    private val settings by inject<GatewaySettings>()

    fun run() {
        if (settings.pushTokenType == PUSH_TOKEN_TYPE_FID) {
            settings.pushTokenType = null
            settings.fcmToken = null
        }
    }
}
