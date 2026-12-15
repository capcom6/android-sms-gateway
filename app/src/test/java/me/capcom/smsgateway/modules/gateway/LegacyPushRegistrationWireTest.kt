package me.capcom.smsgateway.modules.gateway

import com.google.gson.GsonBuilder
import com.google.gson.JsonParser
import me.capcom.smsgateway.extensions.configure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LegacyPushRegistrationWireTest {
    private val gson = GsonBuilder().configure().create()

    @Test
    fun legacyRegistrationOmitsPushTokenType() {
        val json = JsonParser.parseString(
            gson.toJson(
                GatewayApi.DeviceRegisterRequest(
                    name = "device",
                    pushToken = "legacy-fcm-token",
                    simCards = emptyList(),
                )
            )
        ).asJsonObject

        assertEquals("legacy-fcm-token", json["pushToken"].asString)
        assertFalse(json.has("pushTokenType"))
    }

    @Test
    fun modernRegistrationIncludesFidPushTokenType() {
        val json = JsonParser.parseString(
            gson.toJson(
                GatewayApi.DeviceRegisterRequest(
                    name = "device",
                    pushToken = "fid",
                    simCards = emptyList(),
                    pushTokenType = PUSH_TOKEN_TYPE_FID,
                )
            )
        ).asJsonObject

        assertEquals("fid", json["pushTokenType"].asString)
        assertTrue(json.has("pushTokenType"))
    }
}
