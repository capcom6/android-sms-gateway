package me.capcom.smsgateway.data

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

val MIGRATION_7_8 = object : Migration(7, 8) {
    override fun migrate(database: SupportSQLiteDatabase) {
        database.execSQL(
            """
            UPDATE message
            SET validUntil = strftime('%FT%TZ', createdAt / 1000 + 86400, 'unixepoch')
            WHERE validUntil IS NULL AND state = 'Pending'
        """.trimIndent()
        )
    }
}

val MIGRATION_13_14 = object : Migration(13, 14) {
    override fun migrate(database: SupportSQLiteDatabase) {
        // Create a new table with the desired schema (without the text column)
        database.execSQL(
            """
            CREATE TABLE IF NOT EXISTS message_new (
                `id` TEXT NOT NULL,
                `withDeliveryReport` INTEGER NOT NULL DEFAULT 1,
                `simNumber` INTEGER,
                `validUntil` TEXT,
                `isEncrypted` INTEGER NOT NULL DEFAULT 0,
                `skipPhoneValidation` INTEGER NOT NULL DEFAULT 0,
                `priority` INTEGER NOT NULL DEFAULT 0,
                `type` TEXT NOT NULL DEFAULT 'Text',
                `source` TEXT NOT NULL DEFAULT 'Local',
                `content` TEXT NOT NULL,
                `state` TEXT NOT NULL,
                `createdAt` INTEGER NOT NULL DEFAULT 0,
                `processedAt` INTEGER,
                PRIMARY KEY(`id`)
            )
            """.trimIndent()
        )

        // Copy data from the old table to the new table
        database.execSQL(
            """
            INSERT INTO message_new (
                id,
                withDeliveryReport,
                simNumber,
                validUntil,
                isEncrypted,
                skipPhoneValidation,
                priority,
                source,
                type,
                content,
                state,
                createdAt,
                processedAt
            ) SELECT
                id,
                withDeliveryReport,
                simNumber,
                validUntil,
                isEncrypted,
                skipPhoneValidation,
                priority,
                source,
                'Text' AS type,
                '{"text": "' || replace(replace(text, '\\', '\\\\'), '"', '\\"') || '"}' AS content,
                state,
                createdAt,
                processedAt
            FROM message
        """.trimIndent()
        )

        // Drop the old table and rename the new table to the original name
        database.execSQL("DROP TABLE IF EXISTS message")
        database.execSQL("ALTER TABLE message_new RENAME TO message")

        // Create indices
        database.execSQL("CREATE INDEX IF NOT EXISTS index_Message_state ON message (state)")
        database.execSQL("CREATE INDEX IF NOT EXISTS index_Message_createdAt ON message (createdAt)")
        database.execSQL("CREATE INDEX IF NOT EXISTS index_Message_processedAt ON message (processedAt)")
    }
}

val MIGRATION_21_22 = object : Migration(21, 22) {
    override fun migrate(database: SupportSQLiteDatabase) {
        database.execSQL(
            """
            DELETE FROM incoming_messages WHERE 1
        """.trimIndent()
        )
    }
}

/**
 * Re-keys SMS/Data inbox rows (and pending cloud-upload rows) from the legacy
 * `<prefix>:<signed-decimal hashCode>` form to the unified
 * `<prefix>:<unsigned-hex hashCode>` form: both encode the same 32 bits, so
 * `InboxMessage.Text`/`Data` rows re-exported after the upgrade dedupe instead
 * of duplicating. MMS rows keep their legacy ids (not invertible); refresh
 * dedupe for them probes the legacy id via the provider `_id`.
 */
val MIGRATION_25_26 = object : Migration(25, 26) {
    override fun migrate(database: SupportSQLiteDatabase) {
        rekeyLegacyTextDataIds(database, "incoming_messages", "id", "type IN ('SMS', 'DATA_SMS')")
        rekeyLegacyTextDataIds(
            database,
            "gateway__inbox_upload",
            "message_id",
            "type IN ('SMS', 'DATA_SMS')",
        )
    }
}

private fun rekeyLegacyTextDataIds(
    database: SupportSQLiteDatabase,
    table: String,
    idColumn: String,
    where: String,
) {
    // Phase A: collect (rowid, legacyId, newId). rowid is stable across the
    // rekey and unique per row, so it keys the temporary parking keys below.
    val updates = mutableListOf<Triple<Long, String, String>>()
    database.query(
        "SELECT rowid, $idColumn FROM $table WHERE $where AND ($idColumn GLOB '*:[0-9]*' OR $idColumn GLOB '*:-[0-9]*')",
    ).use { cursor ->
        while (cursor.moveToNext()) {
            val legacyId = cursor.getString(1) ?: continue
            val value = legacyId.substringAfter(':').toLongOrNull() ?: continue
            val newId = "${legacyId.substringBefore(':')}:${value.toUInt().toString(16)}"
            updates += Triple(cursor.getLong(0), legacyId, newId)
        }
    }
    // Phase B: park every selected row under a temporary key first. A new key
    // can still belong to another not-yet-migrated legacy row (e.g. legacy
    // text:100 -> text:64 while legacy text:64 exists), so assigning finals
    // in place would skip or strand rows. Temp keys are rowid-unique, start
    // with a control char and use a non-numeric suffix, so they match neither
    // the phase-A GLOB (a re-run cannot re-select parked rows) nor any final
    // id, and cannot collide with real ids.
    fun tempKey(rowid: Long) = "\u0001mig32:$rowid-x"
    updates.forEach { (rowid, _, _) ->
        database.execSQL(
            "UPDATE $table SET $idColumn = ? WHERE rowid = ?",
            arrayOf(tempKey(rowid), rowid),
        )
    }
    // Phase C: assign finals. The NOT EXISTS guard fires only when the final
    // id pre-exists outside this batch (already-unified row or a partially
    // migrated database); same-batch legacy collisions are gone because every
    // selected row was parked in phase B. A skipped row is restored to its
    // legacy id so no row is ever left parked under a temp key — it simply
    // stays unmigrated and dedupes via the legacy probe paths.
    updates.forEach { (rowid, legacyId, newId) ->
        database.execSQL(
            "UPDATE $table SET $idColumn = ? WHERE $idColumn = ? AND NOT EXISTS (SELECT 1 FROM $table WHERE $idColumn = ?)",
            arrayOf(newId, tempKey(rowid), newId),
        )
        database.execSQL(
            "UPDATE $table SET $idColumn = ? WHERE rowid = ? AND $idColumn = ?",
            arrayOf(legacyId, rowid, tempKey(rowid)),
        )
    }
}