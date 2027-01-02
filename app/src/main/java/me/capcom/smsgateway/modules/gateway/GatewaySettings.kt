package me.capcom.smsgateway.modules.gateway

import me.capcom.smsgateway.BuildConfig
import me.capcom.smsgateway.modules.settings.Exporter
import me.capcom.smsgateway.modules.settings.Importer
import me.capcom.smsgateway.modules.settings.KeyValueStorage
import me.capcom.smsgateway.modules.settings.get

class GatewaySettings(
    private val storage: KeyValueStorage,
) : Exporter, Importer {
    enum class NotificationChannel {
        AUTO,
        SSE_ONLY,
    }

    data class RegistrationInfo(
        val id: String,
        val token: String,
        val login: String,
        val password: String?,
        val serverURL: String?
    ) {
        companion object {
            fun from(
                serverURL: String,
                response: GatewayApi.DeviceRegisterResponse
            ): RegistrationInfo {
                return RegistrationInfo(
                    response.id,
                    response.token,
                    response.login,
                    response.password,
                    serverURL,
                )
            }
        }
    }

    var enabled: Boolean
        get() = storage.get<Boolean>(ENABLED) ?: false
        set(value) = storage.set(ENABLED, value)

    val deviceId: String?
        get() = registrationInfo?.id

    var registrationInfo: RegistrationInfo?
        get() = storage.get(REGISTRATION_INFO)
        set(value) = storage.set(REGISTRATION_INFO, value)

    var fcmToken: String?
        get() = storage.get(FCM_TOKEN)
        set(value) = storage.set(FCM_TOKEN, value)

    var pushTokenType: String?
        get() = storage.get(PUSH_TOKEN_TYPE)
        set(value) = storage.set(PUSH_TOKEN_TYPE, value)

    val username: String?
        get() = registrationInfo?.login
    val password: String?
        get() = registrationInfo?.password
    val hasPassword: Boolean
        get() = registrationInfo?.password != null

    fun clearPassword() {
        registrationInfo = registrationInfo?.copy(password = null)
    }

    val serverUrl: String
        get() = storage.get<String?>(CLOUD_URL) ?: PUBLIC_URL
    val privateToken: String?
        get() = storage.get<String>(PRIVATE_TOKEN)

    // The fdroid flavor has no FCM (see PushInterop), so SSE is the only
    // playable transport: force SSE_ONLY regardless of the stored value.
    // Importing AUTO is still stored verbatim but never honored.
    val notificationChannel: NotificationChannel
        get() = if (BuildConfig.FLAVOR == "fdroid") {
            NotificationChannel.SSE_ONLY
        } else {
            storage.get<NotificationChannel>(NOTIFICATION_CHANNEL) ?: NotificationChannel.AUTO
        }

    companion object {
        private const val REGISTRATION_INFO = "REGISTRATION_INFO"
        private const val ENABLED = "ENABLED"
        private const val FCM_TOKEN = "fcm_token"
        private const val PUSH_TOKEN_TYPE = "push_token_type"

        private const val CLOUD_URL = "cloud_url"
        private const val PRIVATE_TOKEN = "private_token"
        private const val NOTIFICATION_CHANNEL = "notification_channel"

        const val PUBLIC_URL = "https://api.sms-gate.app/mobile/v1"
    }

    override fun export(): Map<String, *> {
        return mapOf(
            CLOUD_URL to serverUrl,
            NOTIFICATION_CHANNEL to notificationChannel.name,
        )
    }

    override fun import(data: Map<String, *>): Boolean {
        return data.map {
            when (it.key) {
                CLOUD_URL -> {
                    val url = it.value?.toString() ?: PUBLIC_URL
                    if (url != null && !url.startsWith("https://")) {
                        throw IllegalArgumentException("url must start with https://")
                    }

                    val changed = serverUrl != url

                    storage.set(it.key, url)

                    changed
                }

                PRIVATE_TOKEN -> {
                    val newValue = it.value?.toString()
                    val changed = privateToken != newValue

                    storage.set(it.key, newValue)

                    changed
                }

                NOTIFICATION_CHANNEL -> {
                    val newValue = it.value?.let { NotificationChannel.valueOf(it.toString()) }
                        ?: NotificationChannel.AUTO
                    // Compare effective values: on fdroid the getter always
                    // returns SSE_ONLY, so comparing against the raw imported
                    // AUTO would flag a change on every import. The imported
                    // value is still stored verbatim (see getter).
                    val effectiveNewValue = if (BuildConfig.FLAVOR == "fdroid") {
                        NotificationChannel.SSE_ONLY
                    } else {
                        newValue
                    }
                    val changed = notificationChannel != effectiveNewValue

                    storage.set(it.key, newValue.name)

                    changed
                }

                else -> false
            }
        }.any { it }
    }
}