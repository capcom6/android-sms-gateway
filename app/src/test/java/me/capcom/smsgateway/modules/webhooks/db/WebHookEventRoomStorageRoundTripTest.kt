package me.capcom.smsgateway.modules.webhooks.db

import me.capcom.smsgateway.domain.EntitySource
import me.capcom.smsgateway.modules.webhooks.domain.WebHookEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Method

/**
 * On-disk representation of WebHook.event + legacy/new row round-trip.
 *
 * Owner decision (2026-11-30): NO Room migration / schema version bump.
 * Evidence:
 * - schema 25.json: webHook.event affinity TEXT (no converter, no enum ordinal INTEGER)
 * - no @TypeConverter for WebHookEvent (Converters.kt is Date/List/JsonElement only;
 *   WebhookConverters.kt is WebhookStatus only)
 * - generated WebHooksDao_Impl.__WebHookEvent_enumToString / _stringToEnum store
 *   the enum NAME (SmsSent), NOT the Gson @SerializedName wire value (sms:sent)
 *
 * Legacy rows therefore contain NAME strings of constants that still exist;
 * new message:* rows contain NAME strings of the wave-2 constants. Both load.
 */
class WebHookEventRoomStorageRoundTripTest {

    // --- on-disk representation evidence ---------------------------------

    @Test
    fun `schema 25 declares webHook event as TEXT`() {
        val schema = File(SCHEMA_RELATIVE_PATH)
        assertTrue("schema not found at ${schema.absolutePath}", schema.exists())

        val text = schema.readText()
        // Pin the column affinity: enum is stored as TEXT name, not INTEGER ordinal.
        // Schema JSON is pretty-printed; match the event field block across lines.
        assertTrue(
            "webHook.event must be TEXT in $SCHEMA_RELATIVE_PATH",
            Regex(
                "\"fieldPath\":\\s*\"event\"\\s*,\\s*" +
                    "\"columnName\":\\s*\"event\"\\s*,\\s*" +
                    "\"affinity\":\\s*\"TEXT\""
            ).containsMatchIn(text)
        )
        // Schema version stays 25 - no migration added.
        assertTrue(
            "database version must remain 25",
            text.contains("\"version\": 25")
        )
    }

    @Test
    fun `room generated converter stores enum NAME not gson SerializedName`() {
        val daoImplClass = Class.forName(
            "me.capcom.smsgateway.modules.webhooks.db.WebHooksDao_Impl"
        )
        val db = io.mockk.mockk<androidx.room.RoomDatabase>(relaxed = true)
        val impl = daoImplClass.getConstructor(androidx.room.RoomDatabase::class.java)
            .newInstance(db)

        val enumToString: Method = daoImplClass.getDeclaredMethod(
            "__WebHookEvent_enumToString",
            WebHookEvent::class.java
        ).apply { isAccessible = true }
        val stringToEnum: Method = daoImplClass.getDeclaredMethod(
            "__WebHookEvent_stringToEnum",
            String::class.java
        ).apply { isAccessible = true }

        // Legacy constant: Room stores "SmsSent", wire/Gson value is "sms:sent".
        assertEquals("SmsSent", enumToString.invoke(impl, WebHookEvent.SmsSent))
        assertEquals(WebHookEvent.SmsSent, stringToEnum.invoke(impl, "SmsSent"))
        assertNotEquals(
            "SerializedName must not be the Room column value",
            "sms:sent",
            enumToString.invoke(impl, WebHookEvent.SmsSent)
        )

        // New wave-2 constant: Room stores "MessageSent", wire value is "message:sent".
        assertEquals("MessageSent", enumToString.invoke(impl, WebHookEvent.MessageSent))
        assertEquals(WebHookEvent.MessageSent, stringToEnum.invoke(impl, "MessageSent"))
        assertNotEquals(
            "SerializedName must not be the Room column value",
            "message:sent",
            enumToString.invoke(impl, WebHookEvent.MessageSent)
        )
    }

    // --- round-trip: legacy row seeds, reads back, functions -------------

    @Test
    fun `legacy sms sent on-disk name round-trips to enum`() {
        // Exact string Room's generated converter writes for a pre-wave-2 row.
        val onDisk = "SmsSent"
        val loaded = stringToEnumViaGenerated(onDisk)

        assertEquals(WebHookEvent.SmsSent, loaded)
        // Round-trip stability: writing it back yields the same column value.
        assertEquals(onDisk, enumToStringViaGenerated(loaded))
    }

    @Test
    fun `legacy sms delivered failed cancelled names round-trip`() {
        listOf(
            "SmsDelivered" to WebHookEvent.SmsDelivered,
            "SmsFailed" to WebHookEvent.SmsFailed,
            "SmsCancelled" to WebHookEvent.SmsCancelled,
        ).forEach { (onDisk, expected) ->
            val loaded = stringToEnumViaGenerated(onDisk)
            assertEquals(expected, loaded)
            assertEquals(onDisk, enumToStringViaGenerated(loaded))
        }
    }

    // --- round-trip: new message:* rows work -----------------------------

    @Test
    fun `new message sent on-disk name round-trips to enum`() {
        val onDisk = "MessageSent"
        val loaded = stringToEnumViaGenerated(onDisk)

        assertEquals(WebHookEvent.MessageSent, loaded)
        assertEquals(onDisk, enumToStringViaGenerated(loaded))
    }

    @Test
    fun `new message delivered failed cancelled names round-trip`() {
        listOf(
            "MessageDelivered" to WebHookEvent.MessageDelivered,
            "MessageFailed" to WebHookEvent.MessageFailed,
            "MessageCancelled" to WebHookEvent.MessageCancelled,
        ).forEach { (onDisk, expected) ->
            val loaded = stringToEnumViaGenerated(onDisk)
            assertEquals(expected, loaded)
            assertEquals(onDisk, enumToStringViaGenerated(loaded))
        }
    }

    // --- both kinds coexist; selectByEvent stays exact-equality ----------

    @Test
    fun `legacy and new rows coexist and selectByEvent matches exactly`() {
        val dao = InMemoryWebHooksDao()
        // Seed as the on-disk NAME encoding Room uses (not SerializedName).
        dao.upsert(WebHook("legacy", "https://legacy.example/hook", WebHookEvent.SmsSent, EntitySource.Local))
        dao.upsert(WebHook("new", "https://new.example/hook", WebHookEvent.MessageSent, EntitySource.Local))

        assertEquals(listOf("legacy"), dao.selectByEvent(WebHookEvent.SmsSent).map { it.id })
        assertEquals(listOf("new"), dao.selectByEvent(WebHookEvent.MessageSent).map { it.id })
        // No cross-match: exact equality, both directions.
        assertEquals(emptyList<String>(), dao.selectByEvent(WebHookEvent.SmsDelivered).map { it.id })
        assertEquals(2, dao.select().size)
    }

    // --- helpers ----------------------------------------------------------

    private val daoImplClass = Class.forName(
        "me.capcom.smsgateway.modules.webhooks.db.WebHooksDao_Impl"
    )
    private val impl: Any = daoImplClass
        .getConstructor(androidx.room.RoomDatabase::class.java)
        .newInstance(io.mockk.mockk<androidx.room.RoomDatabase>(relaxed = true))
    private val enumToString: Method = daoImplClass
        .getDeclaredMethod("__WebHookEvent_enumToString", WebHookEvent::class.java)
        .apply { isAccessible = true }
    private val stringToEnum: Method = daoImplClass
        .getDeclaredMethod("__WebHookEvent_stringToEnum", String::class.java)
        .apply { isAccessible = true }

    private fun enumToStringViaGenerated(event: WebHookEvent): String =
        enumToString.invoke(impl, event) as String

    private fun stringToEnumViaGenerated(value: String): WebHookEvent =
        stringToEnum.invoke(impl, value) as WebHookEvent

    /** Minimal in-memory DAO mirroring WebHooksDao exact-equality semantics. */
    private class InMemoryWebHooksDao : WebHooksDao {
        private val stored = linkedMapOf<String, WebHook>()

        override fun select(): List<WebHook> = stored.values.toList()

        override fun selectByEvent(event: WebHookEvent): List<WebHook> =
            stored.values.filter { it.event == event }

        override fun selectBySource(source: EntitySource): List<WebHook> =
            stored.values.filter { it.source == source }

        override fun exists(source: EntitySource, id: String): Boolean =
            stored[id]?.source == source

        override fun upsert(webHook: WebHook) {
            stored[webHook.id] = webHook
        }

        override fun upsertAll(webHooks: List<WebHook>) {
            webHooks.forEach { stored[it.id] = it }
        }

        override fun delete(source: EntitySource, id: String) {
            if (stored[id]?.source == source) stored.remove(id)
        }

        override fun deleteBySource(source: EntitySource) {
            stored.values.filter { it.source == source }
                .map { it.id }
                .forEach { stored.remove(it) }
        }
    }

    companion object {
        // Unit tests run with CWD = android-app/app (Gradle module dir).
        private const val SCHEMA_RELATIVE_PATH =
            "schemas/me.capcom.smsgateway.data.AppDatabase/25.json"
    }
}
