package com.jrobertgardzinski.orchestration.test.messaging;

import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;

import java.util.ArrayList;
import java.util.List;

/**
 * The outbox in tests: an event appended inside a transaction waits for the commit, then goes to
 * the {@link Broker}; a rollback throws it away. An event appended outside any transaction
 * commits alone, as a plain insert would.
 *
 * <p>{@link #sent()} is what left, for a test that checks an {@code AllOrNothing} announced what it
 * should have.
 */
public final class InMemoryOutbox<E> implements FakeTransactions.Participant {

    private final FakeTransactions transactions;
    private final Broker<E> broker;
    private final List<E> staged = new ArrayList<>();
    private final List<E> sent = new ArrayList<>();

    public InMemoryOutbox(FakeTransactions transactions, Broker<E> broker) {
        this.transactions = transactions;
        this.broker = broker;
        transactions.enlist(this);
    }

    public void append(E event) {
        transactions.requireWritable();
        if (transactions.isOpen()) {
            staged.add(event);
        } else {
            release(event);
        }
    }

    /** Every event that left after its commit, in order. */
    public List<E> sent() {
        return List.copyOf(sent);
    }

    @Override
    public void begin() {
        staged.clear();
    }

    @Override
    public void commit() {
        staged.forEach(this::release);
        staged.clear();
    }

    @Override
    public void rollback() {
        staged.clear();
    }

    private void release(E event) {
        sent.add(event);
        broker.enqueue(event);
    }
}
