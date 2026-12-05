package com.jrobertgardzinski.orchestration.once;

import com.jrobertgardzinski.orchestration.AllOrNothing;
import com.jrobertgardzinski.orchestration.ResumableSteps;

/**
 * The messages whose step already ran. The outbox delivers at least once, so the same step can
 * arrive twice; the runner notes the message here in the step's own transaction and skips it the
 * second time.
 *
 * <p>Only {@link AllOrNothing} steps go through it: they have no effects beyond the database, so
 * skipping the duplicate in the database is the whole answer. A {@link ResumableSteps} commits step
 * by step, so it remembers its {@link Progress} instead.
 */
@FunctionalInterface
public interface Inbox {

    /** For a runner that runs no message's step: asking it is a wiring mistake. */
    Inbox NONE = messageId -> {
        throw new IllegalStateException(
                "this runner has no inbox, so it cannot run message " + messageId + " once;"
                        + " build it with one");
    };

    /**
     * Notes the message, in the transaction that is open, and answers whether this is its first
     * delivery. A rollback takes the note back with everything else, so a step that failed runs
     * again on the next delivery.
     */
    boolean firstDelivery(String messageId);
}
