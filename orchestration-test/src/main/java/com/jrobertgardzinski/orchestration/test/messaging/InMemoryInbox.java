package com.jrobertgardzinski.orchestration.test.messaging;

import com.jrobertgardzinski.orchestration.once.Inbox;
import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;

import java.util.HashSet;
import java.util.Set;

/**
 * The inbox in tests: a message noted inside a transaction counts as handled only once that
 * transaction commits. A rollback forgets the note, so the step runs again on the next delivery.
 */
public final class InMemoryInbox implements Inbox, FakeTransactions.Participant {

    private final FakeTransactions transactions;
    private final Set<String> handled = new HashSet<>();
    private final Set<String> staged = new HashSet<>();

    public InMemoryInbox(FakeTransactions transactions) {
        this.transactions = transactions;
        transactions.enlist(this);
    }

    @Override
    public boolean firstDelivery(String messageId) {
        transactions.requireWritable();
        if (handled.contains(messageId) || !staged.add(messageId)) {
            return false;
        }
        if (!transactions.isOpen()) {
            commit();
        }
        return true;
    }

    /** The messages whose step committed. */
    public Set<String> handled() {
        return Set.copyOf(handled);
    }

    @Override
    public void begin() {
        staged.clear();
    }

    @Override
    public void commit() {
        handled.addAll(staged);
        staged.clear();
    }

    @Override
    public void rollback() {
        staged.clear();
    }
}
