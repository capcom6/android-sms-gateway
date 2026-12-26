package me.capcom.smsgateway.data

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Regression test for Greptile finding on MIGRATION_25_26 ("Existing IDs can
 * stay unchanged"): rekeying in place strands a row when its new key still
 * belongs to another legacy row. The migration must park every selected row
 * under a temp key before assigning finals.
 *
 * Expected mappings (legacy signed decimal -> unified unsigned hex):
 *   text:100 -> text:64   (100 decimal == 0x64)
 *   text:64  -> text:40   (64  decimal == 0x40)
 *   text:-5  -> text:fffffffb
 *
 * Pending SMS/Data uploads queued before the unification stored the bare
 * unsigned-hex hashCode (no prefix); the migration must add the `text:`/`data:`
 * prefix selected by `type` so re-export dedupes instead of uploading a second
 * copy: `deadbeef` (SMS) -> `text:deadbeef`, `fffffffb` (DATA_SMS) ->
 * `data:fffffffb`.
 */
@RunWith(AndroidJUnit4::class)
class Migrations25To26Test {

    private fun newDb(name: String): SupportSQLiteDatabase {
        val context: Context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(name)
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(name)
                .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(25) {
                    override fun onCreate(db: SupportSQLiteDatabase) = Unit
                    override fun onUpgrade(
                        db: SupportSQLiteDatabase,
                        oldVersion: Int,
                        newVersion: Int,
                    ) = Unit
                })
                .build(),
        )
        val db = helper.writableDatabase
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS `incoming_messages`
               (`id` TEXT NOT NULL, `type` TEXT NOT NULL, `sender` TEXT NOT NULL, `recipient` TEXT, `simNumber` INTEGER, `subscriptionId` INTEGER, `contentPreview` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"""
        )
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS `gateway__inbox_upload`
               (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `message_id` TEXT NOT NULL, `type` TEXT NOT NULL, `sender_encrypted` TEXT NOT NULL, `recipient_encrypted` TEXT, `sim_number` INTEGER, `message_created_at` INTEGER NOT NULL, `content_encrypted` TEXT NOT NULL, `attachments_encrypted` TEXT)"""
        )
        db.execSQL(
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_gateway__inbox_upload_type_message_id` ON `gateway__inbox_upload` (`type`, `message_id`)"
        )
        return db
    }

    private fun ids(db: SupportSQLiteDatabase, table: String, column: String): Set<String> {
        val result = mutableSetOf<String>()
        db.query("SELECT $column FROM $table").use { c ->
            while (c.moveToNext()) c.getString(0)?.let { result += it }
        }
        return result
    }

    private fun insertIncoming(db: SupportSQLiteDatabase, id: String, type: String) {
        db.execSQL(
            "INSERT INTO incoming_messages (id, type, sender, contentPreview, createdAt) VALUES (?, ?, 'sender', 'preview', 0)",
            arrayOf(id, type),
        )
    }

    private fun insertUpload(db: SupportSQLiteDatabase, messageId: String, type: String) {
        db.execSQL(
            "INSERT INTO gateway__inbox_upload (message_id, type, sender_encrypted, message_created_at, content_encrypted) VALUES (?, ?, 'x', 0, 'x')",
            arrayOf(messageId, type),
        )
    }

    @Test
    fun collidingLegacyIdsAreAllRekeyed() {
        val db = newDb("mig25-test-collision.db")
        try {
            // incoming_messages: chain requires parking — text:100 -> text:64
            // collides with legacy text:64 (-> text:40) until parked.
            insertIncoming(db, "text:100", "SMS")
            insertIncoming(db, "text:64", "SMS")
            insertIncoming(db, "data:-5", "DATA_SMS")
            insertIncoming(db, "text:deadbeef", "SMS") // already unified: untouched
            insertIncoming(db, "mms:1662", "MMS_DOWNLOADED") // MMS rows: untouched
            insertIncoming(db, "text:42", "MMS") // wrong type filter: untouched

            insertUpload(db, "text:100", "SMS")
            insertUpload(db, "text:64", "SMS")
            insertUpload(db, "data:-5", "DATA_SMS")
            insertUpload(db, "mms:1662", "MMS_DOWNLOADED")

            MIGRATION_25_26.migrate(db)

            assertEquals(
                setOf("text:64", "text:40", "data:fffffffb", "text:deadbeef", "mms:1662", "text:42"),
                ids(db, "incoming_messages", "id"),
            )
            assertEquals(
                setOf("text:64", "text:40", "data:fffffffb", "mms:1662"),
                ids(db, "gateway__inbox_upload", "message_id"),
            )
            // No row may be left parked under a temp key.
            assertFalse(ids(db, "incoming_messages", "id").any { it.startsWith("\u0001") })
            assertFalse(ids(db, "gateway__inbox_upload", "message_id").any { it.startsWith("\u0001") })
        } finally {
            db.close()
        }
    }

    @Test
    fun bareHexPendingUploadsGainTypePrefix() {
        val db = newDb("mig25-test-barehex.db")
        try {
            // Legacy pending uploads: bare unsigned hex, no prefix (the old
            // InboxUploadService stored hashCode().toUInt().toString(16)).
            insertUpload(db, "deadbeef", "SMS") // -> text:deadbeef
            insertUpload(db, "fffffffb", "DATA_SMS") // -> data:fffffffb
            // Same hex under both types: prefixes keep them distinct.
            insertUpload(db, "abc123", "SMS") // -> text:abc123
            insertUpload(db, "abc123", "DATA_SMS") // -> data:abc123
            // Final key already occupied by a unified pending row: bare row
            // must be restored, never parked or overwritten over it.
            insertUpload(db, "cafe01", "SMS")
            insertUpload(db, "text:cafe01", "SMS")
            // Untouched: MMS type, already-prefixed legacy decimal (handled by
            // the rekey pass above, seeded here to prove pass ordering), and a
            // non-hex bare id (rejected by validation).
            insertUpload(db, "mms:1662", "MMS_DOWNLOADED")
            insertUpload(db, "text:100", "SMS")
            insertUpload(db, "not-hex!", "SMS")

            MIGRATION_25_26.migrate(db)

            assertEquals(
                setOf(
                    "text:deadbeef",
                    "data:fffffffb",
                    "text:abc123",
                    "data:abc123",
                    "cafe01",
                    "text:cafe01",
                    "mms:1662",
                    "text:64",
                    "not-hex!",
                ),
                ids(db, "gateway__inbox_upload", "message_id"),
            )
            assertFalse(ids(db, "gateway__inbox_upload", "message_id").any { it.startsWith("\u0001") })
        } finally {
            db.close()
        }
    }

    @Test
    fun preExistingFinalIdRowIsKeptAndLegacyRowRestored() {
        val db = newDb("mig25-test-preexisting.db")
        try {
            // Final key already occupied by a unified row: the legacy row
            // must be restored to its legacy id, never parked and never
            // overwritten over the unified row. The pre-existing row uses a
            // hex id containing a letter (`text:ff`) so it does not match
            // the migration's decimal-ID GLOB and is excluded from the
            // batch; legacy `text:255` (0xff == 255) targets that occupied
            // key and exercises the restore path.
            insertIncoming(db, "text:ff", "SMS") // unified row (0xff == 255)
            insertIncoming(db, "text:255", "SMS") // legacy row -> text:ff

            MIGRATION_25_26.migrate(db)

            assertEquals(
                setOf("text:ff", "text:255"),
                ids(db, "incoming_messages", "id"),
            )
            assertFalse(ids(db, "incoming_messages", "id").any { it.startsWith("\u0001") })
        } finally {
            db.close()
        }
    }
}
