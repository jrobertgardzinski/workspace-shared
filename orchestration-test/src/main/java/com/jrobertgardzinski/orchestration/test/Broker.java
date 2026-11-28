package com.jrobertgardzinski.orchestration.test;

/**
 * Where an {@link InMemoryOutbox} lets an event go once its transaction has committed. Two brokers
 * stand behind it: {@link InMemoryBroker}, which a test moves by hand one delivery at a time, and
 * {@link AnyBroker}, which keeps a contract of guarantees and does everything that contract allows.
 *
 * @param <E> the events
 */
public interface Broker<E> {

    /** An event that has left its outbox: it is the broker's from now on. */
    void enqueue(E event);
}
