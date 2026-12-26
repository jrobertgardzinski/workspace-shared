package com.jrobertgardzinski.orchestration.test.messaging;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.function.Consumer;

/**
 * The broker in tests: a queue. An event comes from an {@link InMemoryOutbox} after its transaction
 * commits, and waits until the test delivers it, so the state between two steps can be checked.
 *
 * <p>An observer that throws leaves the event at the head of the queue, as an unacknowledged record
 * is delivered again.
 *
 * @param <E> the events, e.g. a service's sealed interface of domain events
 */
public final class InMemoryBroker<E> implements Broker<E> {

    private static final int SANE_LIMIT = 10_000;

    private final Deque<E> pending = new ArrayDeque<>();
    private final List<Consumer<E>> observers = new ArrayList<>();

    public <T extends E> void subscribe(Class<T> type, Consumer<T> observer) {
        observers.add(event -> {
            if (type.isInstance(event)) {
                observer.accept(type.cast(event));
            }
        });
    }

    @Override
    public void enqueue(E event) {
        pending.addLast(event);
    }

    /** The first event waiting reaches its observers. */
    public void deliverNext() {
        E event = pending.getFirst();
        observers.forEach(observer -> observer.accept(event));
        pending.removeFirst(); // only now: whatever the observers sent went to the tail
    }

    /** Delivers until nothing is left, the events the deliveries caused included. */
    public void deliverAll() {
        for (int delivered = 0; !pending.isEmpty(); delivered++) {
            if (delivered == SANE_LIMIT) {
                throw new IllegalStateException(SANE_LIMIT + " deliveries and still going: an event loop?");
            }
            deliverNext();
        }
    }

    /** The events waiting, in order. */
    public List<E> pending() {
        return List.copyOf(pending);
    }
}
