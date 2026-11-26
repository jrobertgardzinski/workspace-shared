package com.jrobertgardzinski.orchestration;

import java.util.function.Supplier;

/**
 * Opens the transaction the scenario's kind promises: one around an {@link AllOrNothing}, a
 * read-only one around a {@link ReadOnly}, none around a {@link StepByStep} (its steps open their
 * own).
 */
final class TransactionLink implements Link {

    private final Transactions transactions;

    TransactionLink(Transactions transactions) {
        this.transactions = transactions;
    }

    @Override
    public <R> R around(Orchestration<?, ?> orchestration, Supplier<R> rest) {
        return switch (orchestration) {
            case AllOrNothing<?, ?> allOrNothing -> transactions.inTransaction(rest);
            case ReadOnly<?, ?> readOnly -> transactions.inReadOnlyTransaction(rest);
            case StepByStep<?, ?> stepByStep -> rest.get();
        };
    }
}
