package me.capcom.smsgateway.modules.receiver

import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.database.Cursor
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import androidx.core.content.ContextCompat
import me.capcom.smsgateway.modules.logs.LogsService
import me.capcom.smsgateway.modules.logs.db.LogEntry
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Watches [observedUri] on its own handler thread and calls [processNewMessages]
 * on every change and once on start. Subclasses keep their own high-water mark.
 */
abstract class BaseContentObserver(
    private val observedUri: Uri,
    private val source: String,
) : KoinComponent {
    protected val context: Context by inject()
    protected val logsService: LogsService by inject()

    private var handlerThread: HandlerThread? = null
    private var observer: ContentObserver? = null

    // stop() uses quitSafely(), which does not wait for an in-flight scan.
    // Serializing scans keeps a restart's catch-up from re-reading the mark
    // the dying scan is still advancing and emitting the same rows twice.
    private val scanLock = ReentrantLock()

    fun start() {
        if (observer != null) {
            return
        }

        if (!canReadSms()) {
            logsService.insert(
                LogEntry.Priority.WARN,
                MODULE_NAME,
                "$source observer not started because READ_SMS is not granted",
            )
            return
        }

        initializeHighWaterMark()

        val thread = HandlerThread(javaClass.simpleName).apply { start() }
        handlerThread = thread
        val handler = Handler(thread.looper)

        val obs = object : ContentObserver(handler) {
            override fun onChange(selfChange: Boolean) {
                super.onChange(selfChange)
                processChange()
            }
        }
        observer = obs

        // Observe with notifyForDescendants=true so we catch inserts regardless
        // of which internal URI the system provider notifies under.
        context.contentResolver.registerContentObserver(observedUri, true, obs)

        // Catch up rows that arrived while the app process was stopped or before
        // READ_SMS was granted. ContentObserver callbacks are edge-triggered, so
        // already-inserted rows would otherwise remain pending forever.
        handler.post { processChange() }
    }

    fun stop() {
        observer?.let { context.contentResolver.unregisterContentObserver(it) }
        observer = null
        handlerThread?.quitSafely()
        handlerThread = null
    }

    /**
     * Sets the high-water mark to the newest existing row on first start,
     * so rows already in the provider are not processed.
     */
    protected abstract fun initializeHighWaterMark()

    protected abstract fun processNewMessages()

    /**
     * Returns the largest [column] value among the rows of [uri], 0 when there
     * are none, or null when the provider can not be read.
     */
    protected fun queryMax(uri: Uri, column: String): Long? {
        val cursor = try {
            context.contentResolver.query(
                uri,
                arrayOf(column),
                null, null,
                "$column DESC LIMIT 1",
            )
        } catch (e: SecurityException) {
            logsService.insert(
                LogEntry.Priority.WARN,
                MODULE_NAME,
                "Unable to initialize $source high-water mark because provider access was denied",
                mapOf("error" to (e.message ?: e.toString())),
            )
            return null
        } ?: return null

        return cursor.use { c ->
            if (c.moveToFirst()) c.getLong(0) else 0
        }
    }

    protected fun query(
        uri: Uri,
        projection: Array<String>,
        selection: String,
        selectionArgs: Array<String>,
        sortOrder: String,
    ): Cursor? = try {
        context.contentResolver.query(uri, projection, selection, selectionArgs, sortOrder)
    } catch (e: SecurityException) {
        logsService.insert(
            LogEntry.Priority.WARN,
            MODULE_NAME,
            "Skipping $source processing because provider access was denied",
            mapOf("error" to (e.message ?: e.toString())),
        )
        null
    }

    private fun processChange() {
        if (!canReadSms()) {
            logsService.insert(
                LogEntry.Priority.WARN,
                MODULE_NAME,
                "Skipping $source processing because READ_SMS is not granted",
            )
            return
        }

        try {
            scanLock.withLock { processNewMessages() }
        } catch (e: Throwable) {
            logsService.insert(
                LogEntry.Priority.ERROR,
                MODULE_NAME,
                "$source processing failed",
                mapOf(
                    "error" to (e.message ?: e.toString()),
                    "stackTrace" to e.stackTraceToString(),
                ),
            )
        }
    }

    private fun canReadSms(): Boolean = ContextCompat.checkSelfPermission(
        context,
        android.Manifest.permission.READ_SMS,
    ) == PackageManager.PERMISSION_GRANTED
}
