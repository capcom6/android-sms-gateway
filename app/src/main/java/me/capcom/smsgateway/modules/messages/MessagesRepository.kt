package me.capcom.smsgateway.modules.messages

import androidx.lifecycle.LiveData
import androidx.lifecycle.distinctUntilChanged
import com.google.gson.GsonBuilder
import me.capcom.smsgateway.data.dao.MessagesDao
import me.capcom.smsgateway.data.entities.Message
import me.capcom.smsgateway.data.entities.MessageRecipient
import me.capcom.smsgateway.data.entities.MessageType
import me.capcom.smsgateway.data.entities.MessageWithRecipients
import me.capcom.smsgateway.data.entities.MessagesTotals
import me.capcom.smsgateway.domain.MessageContent
import me.capcom.smsgateway.domain.ProcessingState
import me.capcom.smsgateway.modules.messages.data.SendParams
import me.capcom.smsgateway.modules.messages.data.SendRequest
import me.capcom.smsgateway.modules.messages.data.StoredSendRequest
import me.capcom.smsgateway.modules.messages.providers.SimSelector
import java.util.Date

class MessagesRepository(
    private val dao: MessagesDao,
    private val machine: MessageStateService,
) {
    private val gson = GsonBuilder().serializeNulls().create()

    fun selectLast(limit: Int) = dao.selectLast(limit).distinctUntilChanged()

    fun selectLast(limit: Int, state: ProcessingState? = null) =
        dao.selectLastFiltered(limit, state?.name).distinctUntilChanged()

    val messagesTotals: LiveData<MessagesTotals> = dao.getMessagesStats().distinctUntilChanged()

    fun get(id: String): StoredSendRequest {
        return dao.get(id)?.toRequest()
            ?: throw IllegalArgumentException("Message with id $id not found")
    }

    fun enqueue(request: SendRequest): MessageWithRecipients {
        val message = MessageWithRecipients(
            Message(
                id = request.message.id,
                content = request.message.content,
                withDeliveryReport = request.params.withDeliveryReport,
                simNumber = request.params.simNumber,
                validUntil = request.params.validUntil,
                scheduleAt = request.params.scheduleAt,
                isEncrypted = request.message.isEncrypted,
                skipPhoneValidation = request.params.skipPhoneValidation,
                priority = request.params.priority ?: Message.PRIORITY_DEFAULT,
                source = request.source,

                createdAt = request.message.createdAt.time,
            ),
            request.message.phoneNumbers.map {
                MessageRecipient(
                    request.message.id,
                    it,
                    ProcessingState.Pending
                )
            },
        )

        dao.insert(message)

        return message
    }

    fun assignSim(id: String, simNumber: Int) = dao.assignSim(id, simNumber)

    /**
     * @param busySims SIM numbers whose messages must be skipped
     * @param defaultSim SIM number of the messages without an explicit one
     */
    suspend fun getPending(
        order: MessagesSettings.ProcessingOrder,
        busySims: Set<Int> = emptySet(),
        defaultSim: Int = SimSelector.UNKNOWN_SIM,
    ): StoredSendRequest? {
        while (true) {
            val now = Date()
            val message = when (order) {
                MessagesSettings.ProcessingOrder.LIFO -> dao.getPendingLifo(now, busySims, defaultSim)
                MessagesSettings.ProcessingOrder.FIFO -> dao.getPendingFifo(now, busySims, defaultSim)
            } ?: return null

            if (message.state != ProcessingState.Pending) {
                // stored state is not in sync with recipients state -
                // reconciliation goes through the machine (table-gated,
                // per-message lock, silent like the legacy read-side sync)
                machine.syncMessageFromRecipients(message.message.id)
                continue
            }

            return message.toRequest()
        }
    }

    private fun MessageWithRecipients.toRequest(): StoredSendRequest {
        val message = this

        return StoredSendRequest(
            id = message.rowId,
            state = message.state,
            recipients = this.recipients,
            message.message.source,
            me.capcom.smsgateway.modules.messages.data.Message(
                id = message.message.id,
                content = when (message.message.type) {
                    MessageType.Text -> gson.fromJson(
                        message.message.content,
                        MessageContent.Text::class.java
                    )

                    MessageType.Data -> gson.fromJson(
                        message.message.content,
                        MessageContent.Data::class.java
                    )

                    MessageType.Mms -> gson.fromJson(
                        message.message.content,
                        MessageContent.Mms::class.java
                    )
                },
                phoneNumbers = message.recipients.filter { it.state == ProcessingState.Pending }
                    .map { it.phoneNumber },
                isEncrypted = message.message.isEncrypted,
                createdAt = Date(message.message.createdAt),
            ),
            SendParams(
                withDeliveryReport = message.message.withDeliveryReport,
                skipPhoneValidation = message.message.skipPhoneValidation,
                simNumber = message.message.simNumber,
                validUntil = message.message.validUntil,
                scheduleAt = message.message.scheduleAt,
                priority = message.message.priority
            ),
        )
    }
}
