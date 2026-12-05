package com.jrobertgardzinski.closure;

import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.orchestration.transaction.Transactions;

/**
 * A {@link ClosureParticipant} that owes the orchestrator its own confirmation, and therefore has
 * the one step of this protocol whose two halves must not come apart: the mark and the word about
 * it are ONE transaction. Hidden rows with no word owed is the failure mode — the saga waits for a
 * confirmation that will never come — and a word about rows that were never hidden is the other.
 *
 * <p>The axis whose confirmation is built by its consumer instead extends
 * {@link ClosureParticipant} directly and does its own marking; it has no outbox to write into and
 * so no transaction to share. That is the same split the contract tests make between
 * {@code ClosureParticipantContractTest} and {@code AtomicParticipantContractTest}.
 */
public abstract class AtomicClosureParticipant extends ClosureParticipant {

    private final ClosureConfirmations confirmations;
    private final Transactions transactions;

    /**
     * @param transactions the service's own engine, the one its scenarios run on (the
     *                     {@code orchestration} kernel's port: it replaced the {@code UnitOfWork}
     *                     this class was first written against, 2026-12-05)
     */
    protected AtomicClosureParticipant(ClosureConfirmations confirmations, Transactions transactions) {
        this.confirmations = confirmations;
        this.transactions = transactions;
    }

    @Override
    protected final int reserve(String sagaId, UserId leaver) {
        return transactions.inTransaction(() -> {
            int marked = mark(sagaId, leaver);
            confirmations.confirm(sagaId, leaver, marked);
            return marked;
        });
    }

    /** Hide this leaver's rows and answer how many — already inside the confirmation's transaction. */
    protected abstract int mark(String sagaId, UserId leaver);

    /**
     * The transaction the confirmation shares, for the steps that are not confirmed but are still
     * all-or-nothing: the closure, the compensation, and anything an axis publishes with them.
     */
    protected final void inTransaction(Runnable step) {
        transactions.inTransaction(() -> {
            step.run();
            return null;
        });
    }
}
