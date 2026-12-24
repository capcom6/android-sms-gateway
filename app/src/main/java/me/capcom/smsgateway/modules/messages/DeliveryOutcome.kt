package me.capcom.smsgateway.modules.messages

import me.capcom.smsgateway.domain.ProcessingState

/**
 * Outcome of interpreting an Android 17 delivery-report intent.
 * [Resolved] carries the terminal recipient state; [RetryLater] and
 * [Unparsable] leave the recipient state unchanged.
 */
internal sealed interface DeliveryOutcome {
    data class Resolved(val state: ProcessingState, val error: String?) : DeliveryOutcome

    /** Service centre will make more delivery attempts. */
    data object RetryLater : DeliveryOutcome

    /** A PDU was supplied but could not be decoded. */
    data object Unparsable : DeliveryOutcome
}
