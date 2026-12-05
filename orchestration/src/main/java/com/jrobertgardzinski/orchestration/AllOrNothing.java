package com.jrobertgardzinski.orchestration;

import com.jrobertgardzinski.orchestration.once.Inbox;
import com.jrobertgardzinski.orchestration.transaction.Transactions;
import com.jrobertgardzinski.orchestration.transaction.VersionConflict;

import java.util.function.Supplier;

/**
 * The whole scenario is one transaction: a failure in any step takes every step back.
 *
 * <p>This class keeps that promise, in {@code final} methods a scenario cannot override: it opens
 * the transaction around {@link #execute}. The engine comes from the runner as an argument, never
 * through the scenario's constructor, so the scenario has no way to step outside the one
 * transaction. For the same reason it has no effects beyond the database (no Kafka, HTTP, object
 * store or search index inside): an event leaves through the outbox, which commits with the rest.
 *
 * <p>That is also what makes a lost race ({@link VersionConflict}) safe to run again: the
 * rolled-back attempt left nothing behind. Each attempt is a fresh transaction, three at most.
 */
public abstract non-sealed class AllOrNothing<I, O> extends Orchestration<I, O> {

    /** How many times a scenario runs before a {@link VersionConflict} is final. */
    static final int ATTEMPTS_ON_CONFLICT = 3;

    protected AllOrNothing() {
    }

    @Override
    final O run(Transactions transactions, I input) {
        return inOneTransaction(
                transactions,
                () -> execute(input));
    }

    /**
     * The same, for a step a message asked for, once per message: the {@link Inbox} note is taken
     * in the step's own transaction, so it commits with the step, a second delivery is skipped,
     * and a rollback takes the note back with everything else.
     */
    final OrchestrationRunner.Delivery<O> runOnce(
                    Transactions transactions,
                    Inbox inbox,
                    String messageId,
                    I input) {
        return inOneTransaction(
                transactions,
                () -> inbox.firstDelivery(messageId)
                        ? new OrchestrationRunner.Delivery.Handled<>(execute(input))
                        : new OrchestrationRunner.Delivery.Duplicate<>());
    }

    private static <R> R inOneTransaction(Transactions transactions, Supplier<R> work) {
        for (int attempt = 1; ; attempt++) {
            try {
                return transactions.inTransaction(work);
            } catch (VersionConflict conflict) {
                if (attempt == ATTEMPTS_ON_CONFLICT) {
                    throw conflict;
                }
            }
        }
    }
}
