package me.capcom.smsgateway.ui.styles

import me.capcom.smsgateway.R
import me.capcom.smsgateway.domain.ProcessingState
import me.capcom.smsgateway.modules.webhooks.db.WebhookStatus

val ProcessingState.labelRes: Int
    get() = when (this) {
        ProcessingState.Pending -> R.string.state_pending
        ProcessingState.Cancelled -> R.string.state_cancelled
        ProcessingState.Processed -> R.string.state_processed
        ProcessingState.Sent -> R.string.state_sent
        ProcessingState.Delivered -> R.string.state_delivered
        ProcessingState.Failed -> R.string.state_failed
    }

val WebhookStatus.labelRes: Int
    get() = when (this) {
        WebhookStatus.PENDING -> R.string.webhook_status_pending
        WebhookStatus.PROCESSING -> R.string.webhook_status_processing
        WebhookStatus.COMPLETED -> R.string.webhook_status_completed
        WebhookStatus.FAILED -> R.string.webhook_status_failed
        WebhookStatus.PERMANENTLY_FAILED -> R.string.webhook_status_permanently_failed
    }
