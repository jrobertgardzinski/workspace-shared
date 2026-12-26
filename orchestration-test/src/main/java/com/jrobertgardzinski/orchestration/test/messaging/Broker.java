package com.jrobertgardzinski.orchestration.test.messaging;

/**
 * Where an {@link InMemoryOutbox} lets an event go once its transaction has committed:
 * {@link InMemoryBroker}, or a test's own broker with troubles of its own.
 *
 * @param <E> the events
 */
@FunctionalInterface
public interface Broker<E> {

    /** An event that has left its outbox: it is the broker's from now on. */
    void enqueue(E event);
}
