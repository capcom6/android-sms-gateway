package me.capcom.smsgateway.modules.messages

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.telephony.SmsManager
import android.telephony.SmsMessage
import android.telephony.TelephonyManager
import android.util.Base64
import androidx.core.app.ActivityCompat
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.capcom.smsgateway.data.dao.MessagesDao
import me.capcom.smsgateway.data.entities.Message
import me.capcom.smsgateway.data.entities.MessageWithRecipients
import me.capcom.smsgateway.domain.EntitySource
import me.capcom.smsgateway.domain.MessageContent
import me.capcom.smsgateway.domain.ProcessingState
import me.capcom.smsgateway.helpers.PhoneHelper
import me.capcom.smsgateway.helpers.SubscriptionsHelper
import me.capcom.smsgateway.modules.encryption.EncryptionService
import me.capcom.smsgateway.modules.health.domain.CheckResult
import me.capcom.smsgateway.modules.health.domain.Status
import me.capcom.smsgateway.modules.logs.LogsService
import me.capcom.smsgateway.modules.logs.db.LogEntry
import me.capcom.smsgateway.modules.messages.data.MessageSort
import me.capcom.smsgateway.modules.messages.data.SendParams
import me.capcom.smsgateway.modules.messages.data.SendRequest
import me.capcom.smsgateway.modules.messages.data.StoredSendRequest
import me.capcom.smsgateway.modules.messages.exceptions.ConflictException
import me.capcom.smsgateway.modules.messages.workers.LogTruncateWorker
import me.capcom.smsgateway.modules.messages.workers.SendMessagesWorker
import me.capcom.smsgateway.modules.mms.MmsSender
import me.capcom.smsgateway.receivers.EventsReceiver
import java.util.Date
import kotlin.coroutines.coroutineContext

class MessagesService(
    private val context: Context,
    private val settings: MessagesSettings,
    private val dao: MessagesDao,    // todo: use MessagesRepository
    private val messages: MessagesRepository,
    private val encryptionService: EncryptionService,
    private val machine: MessageStateService,
    private val logsService: LogsService,
    private val mmsSender: MmsSender,
) {
    /**
     * Serializes the worker (KEEP/REPLACE) decisions made from the DB snapshot
     * with the enqueues and worker reschedules, so that a concurrent enqueue
     * cannot install a delayed work between the snapshot read and the start call.
     */
    private val sendWorkerLock = Any()

    /**
     * Serializes the actual send of one message across workers. A replacement
     * worker (ExistingWorkPolicy.REPLACE, issue #476) waits here until the
     * in-flight send of the previous worker finishes, then skips the message
     * via the state re-check in sendMessage() instead of sending it twice.
     * Held per message only - never across the rate limit / work hours delays.
     */
    private val sendMutex = Mutex()

    val processingOrder
        get() = settings.processingOrder

    private val countryCode: String? =
        (context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager).networkCountryIso

    //#region Health
    fun healthCheck(): Map<String, CheckResult> {
        val timestamp = System.currentTimeMillis() - 3600 * 1000L
        val failedStats = dao.countFailedFrom(timestamp)
        val processedStats = dao.countProcessedFrom(timestamp)
        return mapOf(
            "failed" to CheckResult(
                when {
                    failedStats.count > 0 && processedStats.count == 0 -> Status.FAIL
                    failedStats.count > 0 -> Status.WARN
                    else -> Status.PASS
                },
                failedStats.count.toLong(),
                "messages",
                "Failed messages for last hour"
            )
        )
    }
    //#endregion

    //#region Lifecycle
    fun start(context: Context) {
        SendMessagesWorker.start(context, true, SendMessagesWorker.IMMEDIATE)
        LogTruncateWorker.start(context)
    }

    fun stop(context: Context) {
        LogTruncateWorker.stop(context)
        SendMessagesWorker.stop(context)
    }
    //#endregion

    //#region Cancel
    suspend fun cancelMessage(id: String): MessageWithRecipients =
        machine.transitionRecipients(id, ProcessingState.Cancelled)
    //#endregion

    //#region Send
    fun enqueueMessage(request: SendRequest): MessageWithRecipients {
        val priority = request.params.priority ?: Message.PRIORITY_DEFAULT
        val scheduleAt = request.params.scheduleAt?.time

        synchronized(sendWorkerLock) {
            val nextScheduled = dao.nextScheduledTime()?.takeIf { it > 0 }

            val message = try {
                messages.enqueue(request)
            } catch (_: android.database.sqlite.SQLiteConstraintException) {
                throw ConflictException()
            }

            val workHoursStart = if (priority < Message.PRIORITY_EXPEDITED) {
                settings.nextWorkHoursStart()
            } else {
                null
            }
            val startTime = when {
                workHoursStart != null && workHoursStart < (nextScheduled ?: 0) -> workHoursStart
                scheduleAt != null
                        && scheduleAt > System.currentTimeMillis()
                        && scheduleAt < (nextScheduled ?: 0) -> scheduleAt

                else -> SendMessagesWorker.IMMEDIATE
            }

            if (startTime == SendMessagesWorker.IMMEDIATE) {
                SendMessagesWorker.start(
                    context,
                    nextScheduled != null || priority >= Message.PRIORITY_EXPEDITED,
                    SendMessagesWorker.IMMEDIATE
                )
            } else {
                SendMessagesWorker.start(context, true, startTime)
            }

            return message
        }
    }
    //#endregion

    //#region Read
    fun getMessage(id: String): MessageWithRecipients? = dao.get(id)

    /**
     * Count messages based on state and date range
     */
    fun countMessages(source: EntitySource, state: ProcessingState?, start: Long, end: Long) =
        dao.count(source, state, start, end)

    /**
     * Get messages with pagination and filtering
     */
    fun selectMessages(
        source: EntitySource,
        state: ProcessingState?,
        start: Long,
        end: Long,
        limit: Int,
        offset: Int,
        sort: MessageSort = MessageSort.CreatedAtDesc
    ) = when (sort) {
        MessageSort.CreatedAtDesc -> dao.selectDescending(source, state, start, end, limit, offset)
        MessageSort.CreatedAtAsc -> dao.selectAscending(source, state, start, end, limit, offset)
    }
    //#endregion

    suspend fun processStateIntent(intent: Intent, resultCode: Int) {
        logsService.insert(
            LogEntry.Priority.DEBUG,
            MODULE_NAME,
            "Status intent received with action ${intent.action} and result code $resultCode",
            mapOf(
                "data" to intent.dataString,
                "uri" to intent.extras?.getString("uri"),
                "pdu" to intent.extras?.getByteArray("pdu")?.joinToString("") { "%02x".format(it) },
            )
        )

        if (intent.action == EventsReceiver.ACTION_MMS_SENT) {
            val id = intent.getStringExtra(EventsReceiver.EXTRA_MESSAGE_ID) ?: return
            val (mmsState, mmsError) = if (resultCode == Activity.RESULT_OK) {
                ProcessingState.Sent to null
            } else {
                ProcessingState.Failed to "MMS send result: ${mmsErrorToMessage(resultCode)}"
            }
            try {
                machine.transitionRecipients(id, mmsState, mmsError)
            } finally {
                MmsSender.cleanup(context, id)
            }
            return
        }

        val (state, error) = when (intent.action) {
            EventsReceiver.ACTION_SENT -> when {
                resultCode != Activity.RESULT_OK -> ProcessingState.Failed to "Send result: " + this.resultToErrorMessage(
                    resultCode
                )

                intent.data != null -> ProcessingState.Sent to null
                else -> return
            }

            EventsReceiver.ACTION_DELIVERED -> when (resultCode) {
                Activity.RESULT_OK -> {
                    val pdu = intent.extras?.getByteArray("pdu")
                    val format = intent.getStringExtra("format")

                    logsService.insert(
                        LogEntry.Priority.DEBUG,
                        MODULE_NAME,
                        "Delivery report received",
                        mapOf(
                            "format" to format,
                            "pduSize" to (pdu?.size ?: 0),
                            "data" to intent.dataString,
                        )
                    )

                    val message = try {
                        if (format != null
                            && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                        ) {
                            SmsMessage.createFromPdu(pdu, format)
                        } else {
                            SmsMessage.createFromPdu(pdu)
                        }
                    } catch (e: Throwable) {
                        logsService.insert(
                            LogEntry.Priority.WARN,
                            MODULE_NAME,
                            "Can't parse delivery report",
                            mapOf(
                                "format" to format,
                                "pdu" to pdu?.joinToString("") { "%02x".format(it) },
                                "error" to e.message,
                            )
                        )
                        null
                    }

                    if (message == null) {
                        logsService.insert(
                            LogEntry.Priority.WARN,
                            MODULE_NAME,
                            "Delivery report has no parsable PDU, leaving recipient state unchanged",
                            mapOf(
                                "format" to format,
                                "pdu" to pdu?.joinToString("") { "%02x".format(it) },
                            )
                        )
                        return
                    } else {
                        val rawStatus = message.status
                        val scAddress = message.serviceCenterAddress
                        val status = if (format == "3gpp2") {
                            rawStatus
                        } else {
                            rawStatus and 0x7F
                        }
                        logsService.insert(
                            LogEntry.Priority.DEBUG,
                            MODULE_NAME,
                            "Delivery report parsed",
                            mapOf(
                                "format" to (format ?: "default(3gpp)"),
                                "rawStatus" to rawStatus,
                                "status" to status,
                                "scAddress" to scAddress,
                            )
                        )

                        when {
                            format == "3gpp2" -> when (rawStatus ushr 24 and 0x3) {
                                0 -> ProcessingState.Delivered to (rawStatus ushr 16 and 0xFF).takeIf { it > 0 }
                                    ?.let { "Delivery result from SC $scAddress: $it" }

                                1 -> return // SC will make more attempts
                                else -> ProcessingState.Failed to
                                    "Delivery result from SC $scAddress: ${rawStatus ushr 16 and 0xFF}"
                            }

                            status < 0b0100000 -> ProcessingState.Delivered to status.takeIf { it > 0 }
                                ?.let { "Delivery result from SC $scAddress: $it" }

                            status < 0b1000000 -> return // SC will make more attempts
                            else -> ProcessingState.Failed to "Delivery result from SC $scAddress: $status"
                        }
                    }
                }

                else -> ProcessingState.Failed to "Delivery result: $resultCode"
            }

            else -> return
        }

        val parts = intent.dataString?.split("|", limit = 2)
        if (parts == null || parts.size < 2) {
            logsService.insert(
                LogEntry.Priority.WARN,
                MODULE_NAME,
                "Can't correlate message state intent: malformed data",
                mapOf(
                    "action" to intent.action,
                    "data" to intent.dataString,
                )
            )
            return
        }
        val (id, phone) = parts

        try {
            machine.transitionRecipient(id, phone, state, error)
        } catch (e: IllegalArgumentException) {
            logsService.insert(
                LogEntry.Priority.WARN,
                MODULE_NAME,
                "Can't update message state: ${e.message}",
                mapOf(
                    "id" to id,
                    "phone" to phone,
                    "state" to state,
                )
            )
        }
    }

    suspend fun truncateLog() {
        val lifetime = settings.logLifetimeDays ?: return

        dao.truncateLog(System.currentTimeMillis() - lifetime * 86400000L)
    }

    internal suspend fun sendPendingMessages() {
        try {
            var previousPriority = Message.PRIORITY_MIN

            while (true) {
                val message = messages.getPending(settings.processingOrder) ?: return
                delay(1L)

                val priority = message.params.priority ?: Message.PRIORITY_DEFAULT

                // apply rate limit if:
                // - message is not expedited
                // - message is expedited and previous message had higher or equal priority
                if (priority < Message.PRIORITY_EXPEDITED
                    || previousPriority >= priority
                ) {
                    applyLimit()
                }

                // skip work hours for expedited messages
                if (priority < Message.PRIORITY_EXPEDITED && applyWorkHoursLimit()) {
                    continue
                }

                val sent = sendMutex.withLock {
                    withContext(NonCancellable) { sendMessage(message) }
                }
                if (!sent) {
                    // if message was not sent - don't need any delay before next message
                    continue
                }

                // don't apply delay for expedited messages
                if (priority >= Message.PRIORITY_EXPEDITED && previousPriority < priority) {
                    previousPriority = priority
                    continue
                }

                previousPriority = priority

                settings.sendIntervalRange?.let {
                    delay(it.random() * 1000L)
                }
            }
        } finally {
            if (coroutineContext.isActive) {
                synchronized(sendWorkerLock) {
                    // After processing all pending messages, check if there are any scheduled messages for the future
                    val nextScheduledTime = dao.nextScheduledTime() ?: 0
                    if (nextScheduledTime > System.currentTimeMillis()) {
                        SendMessagesWorker.start(context, true, nextScheduledTime)
                    }
                }
            }
        }
    }

    private suspend fun applyLimit() {
        if (!settings.limitEnabled) {
            return
        }

        val processedStats =
            dao.countProcessedFrom(System.currentTimeMillis() - settings.limitPeriod.duration)
        if (processedStats.count < settings.limitValue) {
            return
        }

        delay(settings.limitPeriod.duration - (System.currentTimeMillis() - processedStats.lastTimestamp) + 1000L)
    }

    /**
     * Delays message sending until work hours start if outside work hours.
     *
     * @return `true` if the current message should be skipped because due
     * expedited messages must be sent first
     */
    private suspend fun applyWorkHoursLimit(): Boolean {
        val nextStart = settings.nextWorkHoursStart() ?: return false

        val delayMs = nextStart - System.currentTimeMillis()
        if (delayMs > 0) {
            val shouldDelay = synchronized(sendWorkerLock) {
                if (dao.countExpeditedDue(Message.PRIORITY_EXPEDITED, Date()) > 0) {
                    logsService.insert(
                        LogEntry.Priority.DEBUG,
                        MODULE_NAME,
                        "Deferring message outside work hours: expedited messages are due",
                    )
                    false
                } else {
                    SendMessagesWorker.start(context, true, nextStart)
                    true
                }
            }
            if (shouldDelay) {
                delay(delayMs)
            }

            return !shouldDelay
        }

        return false
    }

    /**
     * @return `true` if message was sent
     */
    private suspend fun sendMessage(request: StoredSendRequest): Boolean {
        // Re-check state under the send mutex: while we waited for the slot,
        // another worker may have already sent this message (REPLACE race,
        // #476) or it may have been cancelled while in queue. A missing row is
        // skipped too - there is nothing left to send or to transition.
        val currentState = dao.get(request.message.id)?.message?.state
        if (currentState != ProcessingState.Pending) {
            logsService.insert(
                LogEntry.Priority.INFO,
                MODULE_NAME,
                "Skipping message ${request.message.id} in state $currentState",
            )
            return false
        }

        if (request.params.validUntil?.before(Date()) == true) {
            machine.transitionRecipients(request.message.id, ProcessingState.Failed, "TTL expired")
            return false
        }

        try {
            when (request.message.content) {
                is MessageContent.Mms -> sendMMS(request)
                else -> sendSMS(request)
            }
            return true
        } catch (e: Exception) {
            e.printStackTrace()
            machine.transitionRecipients(
                request.message.id,
                ProcessingState.Failed,
                "Can't send message: " + e.message
            )
        }

        return false
    }

    private suspend fun sendMMS(request: StoredSendRequest) {
        val message = request.message
        val id = message.id
        val content = message.content as MessageContent.Mms

        val simNumber = selectSimNumber(request.id, request.params)
        if (request.params.simNumber == null && simNumber != null) {
            dao.updateSimNumber(id, simNumber + 1)
        }

        // Resolve a subscription ID + MSISDN from the chosen SIM slot (if any).
        // Verizon and some other US carriers silently drop MMS whose From
        // header is the insert-address-token, so we pass an explicit MSISDN
        // whenever the platform exposes one.
        val subscriptionId = simNumber?.let { SubscriptionsHelper.getSubscriptionId(context, it) }
        val fromMsisdn = simNumber?.let { SubscriptionsHelper.getPhoneNumber(context, it) }
            ?: SubscriptionsHelper.getActiveSimCards(context)?.firstOrNull()?.phoneNumber

        val decryptedContent = if (message.isEncrypted) {
            MessageContent.Mms(
                subject = content.subject?.let { encryptionService.decrypt(it) },
                text = content.text?.let { encryptionService.decrypt(it) },
                attachments = content.attachments.map {
                    it.copy(
                        name = it.name?.let { v -> encryptionService.decrypt(v) },
                        data = encryptionService.decrypt(it.data)
                    )
                }
            )
        } else content

        val recipients = message.phoneNumbers.map { source ->
            decryptAndNormalizePhone(
                source,
                message.isEncrypted,
                request.params.skipPhoneValidation
            )
        }

        dao.updatePartsCount(id, 1 + decryptedContent.attachments.size)

        // Don't set fromMsisdn — insert-address-token lets the MMSC fill
        // the From field, which matches how Google Messages composes its
        // PDUs and is what Verizon's MMSC expects.
        mmsSender.send(id, recipients, decryptedContent, subscriptionId, fromMsisdn)

        // Move all recipients out of Pending immediately so the worker loop
        // does not re-pull this message while we wait for ACTION_MMS_SENT.
        // State transitions to Sent/Failed are driven by processStateIntent.
        // Only transition recipients that are still Pending: if the
        // ACTION_MMS_SENT callback already recorded Sent/Failed, the terminal
        // state must not be overwritten.
        try {
            machine.transitionRecipients(id, ProcessingState.Processed)
        } catch (_: IllegalStateException) {
            // The ACTION_MMS_SENT callback already advanced recipients to
            // Sent/Failed before this call executed. This is a benign race
            // condition; the callback owns the final state.
        }
    }

    private fun selectSimNumber(id: Long, params: SendParams): Int? {
        if (params.simNumber != null) {
            return params.simNumber - 1
        }

        val simSlots = SubscriptionsHelper.selectAvailableSimSlots(context)?.sorted() ?: return null
        if (simSlots.isEmpty()) {
            throw RuntimeException("No SIMs found")
        }

        return when (settings.simSelectionMode) {
            MessagesSettings.SimSelectionMode.OSDefault -> null
            MessagesSettings.SimSelectionMode.RoundRobin -> simSlots[(id % simSlots.size).toInt()]
            MessagesSettings.SimSelectionMode.Random -> simSlots.random()
        }
    }

    private suspend fun sendSMS(request: StoredSendRequest) {
        val message = request.message
        val id = message.id

        val simNumber = selectSimNumber(request.id, request.params)
        val smsManager: SmsManager = getSmsManager(simNumber)

        if (request.params.simNumber == null && simNumber != null) {
            dao.updateSimNumber(id, simNumber + 1)
        }

        val sendFn: (String, PendingIntent, PendingIntent?) -> Unit =
            when (val content = message.content) {
                is MessageContent.Text -> {
                    // Handle text messages
                    val text = when (message.isEncrypted) {
                        true -> encryptionService.decrypt(content.text)
                        false -> content.text
                    }

                    val parts = smsManager.divideMessage(text)
                    dao.updatePartsCount(id, parts.size)

                    if (parts.size > 1) {
                        { phoneNumber: String, sentIntent: PendingIntent, deliveredIntent: PendingIntent? ->
                            smsManager.sendMultipartTextMessage(
                                phoneNumber,
                                null,
                                parts,
                                ArrayList(List(parts.size) { sentIntent }),
                                deliveredIntent?.let { intent -> ArrayList(List(parts.size) { intent }) }
                            )
                        }
                    } else {
                        { phoneNumber: String, sentIntent: PendingIntent, deliveredIntent: PendingIntent? ->
                            smsManager.sendTextMessage(
                                phoneNumber,
                                null,
                                text,
                                sentIntent,
                                deliveredIntent
                            )
                        }
                    }
                }

                is MessageContent.Mms ->
                    throw IllegalStateException("MMS content must be handled via sendMMS")

                is MessageContent.Data -> {
                    val data = when (message.isEncrypted) {
                        true -> encryptionService.decrypt(content.data)
                        false -> content.data
                    }
                    val decodedData = try {
                        Base64.decode(data, Base64.DEFAULT)
                    } catch (e: IllegalArgumentException) {
                        throw IllegalArgumentException(
                            "Invalid Base64 data for message ${message.id}",
                            e
                        )
                    }
                    dao.updatePartsCount(id, 1);

                    { phoneNumber: String, sentIntent: PendingIntent, deliveredIntent: PendingIntent? ->
                        smsManager.sendDataMessage(
                            phoneNumber,
                            null,  // scAddress
                            content.port.toShort(),
                            decodedData,
                            sentIntent,
                            deliveredIntent
                        )
                    }
                }
            }

        request.message.phoneNumbers
            .forEach { sourcePhoneNumber ->
                val requestCode = id.hashCode()
                val sentIntent = PendingIntent.getBroadcast(
                    context,
                    requestCode,
                    Intent(
                        EventsReceiver.ACTION_SENT,
                        Uri.parse("$id|$sourcePhoneNumber"),
                        context,
                        EventsReceiver::class.java
                    ),
                    PendingIntent.FLAG_MUTABLE
                )
                val deliveredIntent = when (request.params.withDeliveryReport) {
                    false -> null
                    true -> PendingIntent.getBroadcast(
                        context,
                        requestCode,
                        Intent(
                            EventsReceiver.ACTION_DELIVERED,
                            Uri.parse("$id|$sourcePhoneNumber"),
                            context,
                            EventsReceiver::class.java
                        ),
                        PendingIntent.FLAG_MUTABLE
                    )
                }

                logsService.insert(
                    LogEntry.Priority.DEBUG,
                    MODULE_NAME,
                    "Sending SMS",
                    mapOf(
                        "id" to id,
                        "phone" to sourcePhoneNumber,
                        "withDeliveryReport" to request.params.withDeliveryReport,
                        "deliveryIntent" to (deliveredIntent != null),
                        "simNumber" to simNumber,
                    )
                )

                try {
                    val normalizedPhoneNumber = decryptAndNormalizePhone(
                        sourcePhoneNumber, message.isEncrypted, request.params.skipPhoneValidation,
                    )

                    sendFn(normalizedPhoneNumber, sentIntent, deliveredIntent)

                    machine.transitionRecipient(id, sourcePhoneNumber, ProcessingState.Processed)
                } catch (th: Throwable) {
                    logsService.insert(
                        LogEntry.Priority.ERROR,
                        MODULE_NAME,
                        "Can't send message: " + th.message,
                        mapOf(
                            "stacktrace" to th.stackTraceToString(),
                        )
                    )

                    machine.transitionRecipient(
                        id,
                        sourcePhoneNumber,
                        ProcessingState.Failed,
                        "sendSMS: " + th.message
                    )
                }
            }
    }

    @SuppressLint("NewApi")
    private fun getSmsManager(simNumber: Int?): SmsManager {
        return if (simNumber != null) {
            if (ActivityCompat.checkSelfPermission(
                    context,
                    Manifest.permission.READ_PHONE_STATE
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                throw UnsupportedOperationException("SIM selection requires READ_PHONE_STATE permission")
            }

            val subscriptionManager = SubscriptionsHelper.getSubscriptionsManager(context)
                ?: throw UnsupportedOperationException("SIM selection available from API 22")

            subscriptionManager.activeSubscriptionInfoList.find {
                it.simSlotIndex == simNumber
            }?.let {
                if (Build.VERSION.SDK_INT < 31) {
                    @Suppress("DEPRECATION")
                    SmsManager.getSmsManagerForSubscriptionId(it.subscriptionId)
                } else {
                    context.getSystemService(SmsManager::class.java)
                        .createForSubscriptionId(it.subscriptionId)
                }
            } ?: throw UnsupportedOperationException("SIM ${simNumber + 1} not found")
        } else {
            if (Build.VERSION.SDK_INT < 31) {
                @Suppress("DEPRECATION")
                SmsManager.getDefault()
            } else {
                context.getSystemService(SmsManager::class.java)
            }
        }
    }

    private fun mmsErrorToMessage(resultCode: Int): String {
        return when (resultCode) {
            Activity.RESULT_OK -> "OK"
            SmsManager.MMS_ERROR_UNSPECIFIED -> "MMS_ERROR_UNSPECIFIED (An unspecified error occurred)"
            SmsManager.MMS_ERROR_INVALID_APN -> "MMS_ERROR_INVALID_APN (The APN is invalid)"
            SmsManager.MMS_ERROR_UNABLE_CONNECT_MMS -> "MMS_ERROR_UNABLE_CONNECT_MMS (Unable to connect to the MMS service)"
            SmsManager.MMS_ERROR_HTTP_FAILURE -> "MMS_ERROR_HTTP_FAILURE (HTTP failure during MMS transfer)"
            SmsManager.MMS_ERROR_IO_ERROR -> "MMS_ERROR_IO_ERROR (An I/O error occurred)"
            SmsManager.MMS_ERROR_RETRY -> "MMS_ERROR_RETRY (The carrier indicated a retry is needed)"
            SmsManager.MMS_ERROR_CONFIGURATION_ERROR -> "MMS_ERROR_CONFIGURATION_ERROR (MMS configuration error)"
            SmsManager.MMS_ERROR_NO_DATA_NETWORK -> "MMS_ERROR_NO_DATA_NETWORK (No data network available)"
            else -> "Unknown MMS error: $resultCode"
        }
    }

    private suspend fun decryptAndNormalizePhone(
        source: String,
        isEncrypted: Boolean,
        skipValidation: Boolean,
    ): String {
        val phone = if (isEncrypted) encryptionService.decrypt(source) else source
        return if (skipValidation) {
            phone.filter { it.isDigit() || it == '+' || it == '*' || it == '#' }
        } else {
            PhoneHelper.filterPhoneNumber(phone, countryCode ?: "RU")
        }
    }

    private fun resultToErrorMessage(resultCode: Int): String {
        return when (resultCode) {
            SmsManager.RESULT_ERROR_NONE -> "RESULT_ERROR_NONE (No error)"
            SmsManager.RESULT_ERROR_GENERIC_FAILURE -> "RESULT_ERROR_GENERIC_FAILURE (Generic failure cause)"
            SmsManager.RESULT_ERROR_RADIO_OFF -> "RESULT_ERROR_RADIO_OFF (Failed because radio was explicitly turned off)"
            SmsManager.RESULT_ERROR_NULL_PDU -> "RESULT_ERROR_NULL_PDU (Failed because no PDU provided)"
            SmsManager.RESULT_ERROR_NO_SERVICE -> "RESULT_ERROR_NO_SERVICE (Failed because service is currently unavailable)"
            SmsManager.RESULT_ERROR_LIMIT_EXCEEDED -> "RESULT_ERROR_LIMIT_EXCEEDED (Failed because we reached the sending queue limit)"
            SmsManager.RESULT_ERROR_FDN_CHECK_FAILURE -> "RESULT_ERROR_FDN_CHECK_FAILURE (Failed because FDN is enabled)"
            SmsManager.RESULT_ERROR_SHORT_CODE_NOT_ALLOWED -> "RESULT_ERROR_SHORT_CODE_NOT_ALLOWED (Failed because user denied the sending of this short code)"
            SmsManager.RESULT_ERROR_SHORT_CODE_NEVER_ALLOWED -> "RESULT_ERROR_SHORT_CODE_NEVER_ALLOWED (Failed because the user has denied this app ever send premium short codes)"
            SmsManager.RESULT_RADIO_NOT_AVAILABLE -> "RESULT_RADIO_NOT_AVAILABLE (Failed because the radio was not available)"
            SmsManager.RESULT_NETWORK_REJECT -> "RESULT_NETWORK_REJECT (Failed because of network rejection)"
            SmsManager.RESULT_INVALID_ARGUMENTS -> "RESULT_INVALID_ARGUMENTS (Failed because of invalid arguments)"
            SmsManager.RESULT_INVALID_STATE -> "RESULT_INVALID_STATE (Failed because of an invalid state)"
            SmsManager.RESULT_NO_MEMORY -> "RESULT_NO_MEMORY (Failed because there is no memory)"
            SmsManager.RESULT_INVALID_SMS_FORMAT -> "RESULT_INVALID_SMS_FORMAT (Failed because the SMS format is not valid)"
            SmsManager.RESULT_SYSTEM_ERROR -> "RESULT_SYSTEM_ERROR (Failed because of a system error)"
            SmsManager.RESULT_MODEM_ERROR -> "RESULT_MODEM_ERROR (Failed because of a modem error)"
            SmsManager.RESULT_NETWORK_ERROR -> "RESULT_NETWORK_ERROR (Failed because of a network error)"
            SmsManager.RESULT_ENCODING_ERROR -> "RESULT_ENCODING_ERROR (Failed because of an encoding error)"
            SmsManager.RESULT_INVALID_SMSC_ADDRESS -> "RESULT_INVALID_SMSC_ADDRESS (Failed because of an invalid SMSC address)"
            SmsManager.RESULT_OPERATION_NOT_ALLOWED -> "RESULT_OPERATION_NOT_ALLOWED (Failed because the operation is not allowed)"
            SmsManager.RESULT_INTERNAL_ERROR -> "RESULT_INTERNAL_ERROR (Failed because of an internal error)"
            SmsManager.RESULT_NO_RESOURCES -> "RESULT_NO_RESOURCES (Failed because there are no resources)"
            SmsManager.RESULT_CANCELLED -> "RESULT_CANCELLED (Failed because the operation was cancelled)"
            SmsManager.RESULT_REQUEST_NOT_SUPPORTED -> "RESULT_REQUEST_NOT_SUPPORTED (Failed because the request is not supported)"
            SmsManager.RESULT_NO_BLUETOOTH_SERVICE -> "RESULT_NO_BLUETOOTH_SERVICE (Failed sending via Bluetooth because the Bluetooth service is not available)"
            SmsManager.RESULT_INVALID_BLUETOOTH_ADDRESS -> "RESULT_INVALID_BLUETOOTH_ADDRESS (Failed sending via Bluetooth because the Bluetooth device address is invalid)"
            SmsManager.RESULT_BLUETOOTH_DISCONNECTED -> "RESULT_BLUETOOTH_DISCONNECTED (Failed sending via Bluetooth because Bluetooth disconnected)"
            SmsManager.RESULT_UNEXPECTED_EVENT_STOP_SENDING -> "RESULT_UNEXPECTED_EVENT_STOP_SENDING (Failed because the user denied or canceled the dialog displayed for a premium shortcode SMS or rate-limited SMS)"
            SmsManager.RESULT_SMS_BLOCKED_DURING_EMERGENCY -> "RESULT_SMS_BLOCKED_DURING_EMERGENCY (Failed sending during an emergency call)"
            SmsManager.RESULT_SMS_SEND_RETRY_FAILED -> "RESULT_SMS_SEND_RETRY_FAILED (Failed to send an SMS retry)"
            SmsManager.RESULT_REMOTE_EXCEPTION -> "RESULT_REMOTE_EXCEPTION (Set by BroadcastReceiver to indicate a remote exception while handling a message)"
            SmsManager.RESULT_NO_DEFAULT_SMS_APP -> "RESULT_NO_DEFAULT_SMS_APP (Set by BroadcastReceiver to indicate there's no default SMS app)"
            SmsManager.RESULT_RIL_RADIO_NOT_AVAILABLE -> "RESULT_RIL_RADIO_NOT_AVAILABLE (The radio did not start or is resetting)"
            SmsManager.RESULT_RIL_SMS_SEND_FAIL_RETRY -> "RESULT_RIL_SMS_SEND_FAIL_RETRY (The radio failed to send the SMS and needs to retry)"
            SmsManager.RESULT_RIL_NETWORK_REJECT -> "RESULT_RIL_NETWORK_REJECT (The SMS request was rejected by the network)"
            SmsManager.RESULT_RIL_INVALID_STATE -> "RESULT_RIL_INVALID_STATE (The radio returned an unexpected request for the current state)"
            SmsManager.RESULT_RIL_INVALID_ARGUMENTS -> "RESULT_RIL_INVALID_ARGUMENTS (The radio received invalid arguments in the request)"
            SmsManager.RESULT_RIL_NO_MEMORY -> "RESULT_RIL_NO_MEMORY (The radio didn't have sufficient memory to process the request)"
            SmsManager.RESULT_RIL_REQUEST_RATE_LIMITED -> "RESULT_RIL_REQUEST_RATE_LIMITED (The radio denied the operation due to overly-frequent requests)"
            SmsManager.RESULT_RIL_INVALID_SMS_FORMAT -> "RESULT_RIL_INVALID_SMS_FORMAT (The radio returned an error indicating invalid SMS format)"
            SmsManager.RESULT_RIL_SYSTEM_ERR -> "RESULT_RIL_SYSTEM_ERR (The radio encountered a platform or system error)"
            SmsManager.RESULT_RIL_ENCODING_ERR -> "RESULT_RIL_ENCODING_ERR (The SMS message was not encoded properly)"
            SmsManager.RESULT_RIL_INVALID_SMSC_ADDRESS -> "RESULT_RIL_INVALID_SMSC_ADDRESS (The specified SMSC address was invalid)"
            SmsManager.RESULT_RIL_MODEM_ERR -> "RESULT_RIL_MODEM_ERR (The vendor RIL received an unexpected or incorrect response)"
            SmsManager.RESULT_RIL_NETWORK_ERR -> "RESULT_RIL_NETWORK_ERR (The radio received an error from the network)"
            SmsManager.RESULT_RIL_INTERNAL_ERR -> "RESULT_RIL_INTERNAL_ERR (The modem encountered an unexpected error scenario while handling the request)"
            SmsManager.RESULT_RIL_REQUEST_NOT_SUPPORTED -> "RESULT_RIL_REQUEST_NOT_SUPPORTED (The request was not supported by the radio)"
            SmsManager.RESULT_RIL_INVALID_MODEM_STATE -> "RESULT_RIL_INVALID_MODEM_STATE (The radio cannot process the request in the current modem state)"
            SmsManager.RESULT_RIL_NETWORK_NOT_READY -> "RESULT_RIL_NETWORK_NOT_READY (The network is not ready to perform the request)"
            SmsManager.RESULT_RIL_OPERATION_NOT_ALLOWED -> "RESULT_RIL_OPERATION_NOT_ALLOWED (The radio reports the request is not allowed)"
            SmsManager.RESULT_RIL_NO_RESOURCES -> "RESULT_RIL_NO_RESOURCES (There are insufficient resources to process the request)"
            SmsManager.RESULT_RIL_CANCELLED -> "RESULT_RIL_CANCELLED (The request has been cancelled)"
            SmsManager.RESULT_RIL_SIM_ABSENT -> "RESULT_RIL_SIM_ABSENT (The radio failed to set the location where the CDMA subscription can be retrieved because the SIM or RUIM is absent)"
            SmsManager.RESULT_RIL_SIMULTANEOUS_SMS_AND_CALL_NOT_ALLOWED -> "RESULT_RIL_SIMULTANEOUS_SMS_AND_CALL_NOT_ALLOWED (1X voice and SMS are not allowed simultaneously)"
            SmsManager.RESULT_RIL_ACCESS_BARRED -> "RESULT_RIL_ACCESS_BARRED (Access is barred)"
            SmsManager.RESULT_RIL_BLOCKED_DUE_TO_CALL -> "RESULT_RIL_BLOCKED_DUE_TO_CALL (SMS is blocked due to call control, e.g., resource unavailable in the SMR entity)"
            SmsManager.RESULT_RIL_GENERIC_ERROR -> "RESULT_RIL_GENERIC_ERROR (A RIL error occurred during the SMS send)"
            else -> "Unknown error code: $resultCode."
        }
    }
}
