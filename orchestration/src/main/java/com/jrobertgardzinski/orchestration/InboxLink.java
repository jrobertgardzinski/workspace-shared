package com.jrobertgardzinski.orchestration;

import java.util.function.Supplier;

/**
 * Lets a message's step run once: notes the message in the {@link Inbox} and skips the step when
 * the note was there already. It sits INSIDE the transaction link, so the note commits with the
 * step and a rollback takes both back.
 */
final class InboxLink {

    private final Inbox inbox;
    private final String messageId;

    InboxLink(Inbox inbox, String messageId) {
        this.inbox = inbox;
        this.messageId = messageId;
    }

    <O> OrchestrationRunner.Delivery<O> around(Supplier<O> step) {
        if (!inbox.firstDelivery(messageId)) {
            return new OrchestrationRunner.Delivery.Duplicate<>();
        }
        return new OrchestrationRunner.Delivery.Handled<>(step.get());
    }
}
