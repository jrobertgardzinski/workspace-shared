package com.jrobertgardzinski.orchestration.test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * The broker in tests: Observer with a queue, so the asynchronous chain of scenarios can be checked
 * without Kafka but with Kafka's troubles.
 *
 * <p>GoF's Observer calls its observers at once, in the same call. Here that would lie: the next
 * step would run inside the previous one's transaction, a {@code StepByStep} would quietly become
 * an {@code AllOrNothing}, and neither the state between steps nor a crash between them could be
 * checked. So the broker keeps three rules:
 * <ol>
 *   <li>Only after the commit: events arrive from {@link InMemoryOutbox} when the transaction
 *       commits, and never when it rolls back.</li>
 *   <li>Not at once: events wait in the queue, and the test moves them, one at a time
 *       ({@link #deliverNext()}).</li>
 *   <li>Maliciously, on request: a duplicate ({@link #duplicateNext()}), a stuck event
 *       ({@link #holdNext()}), another order between DIFFERENT keys ({@link #swapNext()}). One key
 *       keeps its order, as one Kafka partition does: a held event holds back the later events of
 *       its key.</li>
 * </ol>
 *
 * <p>A subscription does what a Kafka consumer does in infrastructure: it asks the runner for the
 * next scenario. An observer that throws leaves the event at the head of the queue, as an
 * unacknowledged record is delivered again. In production the outbox and Kafka stay: events kept in
 * memory die with the process.
 *
 * @param <E> the events, e.g. a service's sealed interface of domain events
 */
public final class InMemoryBroker<E> implements Broker<E> {

    /** One event on its way: {@code id} stays the same on a duplicate, so an inbox can spot it. */
    public record Message<E>(String id, String key, E payload) {
    }

    private record Subscription<E, T extends E>(Class<T> type, Consumer<Message<T>> observer) {

        @SuppressWarnings("unchecked")
        void offer(Message<E> message) {
            if (type.isInstance(message.payload())) {
                observer.accept((Message<T>) message);
            }
        }
    }

    private static final int SANE_LIMIT = 10_000;

    private final Function<E, String> keyOf;
    private final Deque<Message<E>> pending = new ArrayDeque<>();
    private final Deque<Message<E>> held = new ArrayDeque<>();
    private final List<Subscription<E, ?>> subscriptions = new ArrayList<>();

    /** @param keyOf the message key, e.g. the aggregate's id: one key's events keep their order */
    public InMemoryBroker(Function<E, String> keyOf) {
        this.keyOf = keyOf;
    }

    public <T extends E> void subscribe(Class<T> type, Consumer<Message<T>> observer) {
        subscriptions.add(new Subscription<>(type, observer));
    }

    /** Called by {@link InMemoryOutbox} when a transaction committed, never before. */
    @Override
    public void enqueue(E event) {
        pending.addLast(new Message<>(UUID.randomUUID().toString(), keyOf.apply(event), event));
    }

    /** One tick of asynchrony: the first event whose key is not held reaches its observers. */
    public void deliverNext() {
        Message<E> message = takeNextDeliverable();
        try {
            subscriptions.forEach(subscription -> subscription.offer(message));
        } catch (RuntimeException observerFailed) {
            pending.addFirst(message);
            throw observerFailed;
        }
    }

    /** Delivers until nothing deliverable is left, the events the deliveries caused included. */
    public void deliverAll() {
        for (int delivered = 0; hasDeliverable(); delivered++) {
            if (delivered == SANE_LIMIT) {
                throw new IllegalStateException(SANE_LIMIT + " deliveries and still going: an event loop?");
            }
            deliverNext();
        }
    }

    /** The next event will arrive twice, with the same id. */
    public void duplicateNext() {
        pending.addFirst(peekNext());
    }

    /** The next event gets stuck (a slow partition, a dead letter queue) until {@link #releaseHeld()}. */
    public void holdNext() {
        held.addLast(takeNextDeliverable());
    }

    /** The stuck events come back, ahead of everything else. */
    public void releaseHeld() {
        while (!held.isEmpty()) {
            pending.addFirst(held.removeLast());
        }
    }

    /** The next two events swap places. Refused for one key: one key keeps its order. */
    public void swapNext() {
        if (pending.size() < 2) {
            throw new IllegalStateException("fewer than two events are waiting");
        }
        Message<E> first = pending.removeFirst();
        Message<E> second = pending.removeFirst();
        if (first.key().equals(second.key())) {
            // back as they were
            pending.addFirst(second);
            pending.addFirst(first);
            throw new IllegalStateException("both events have key " + first.key() + ", and one key keeps its order");
        }
        pending.addFirst(first);
        pending.addFirst(second);
    }

    /** The events waiting, in order. */
    public List<E> pending() {
        return pending.stream().map(Message::payload).toList();
    }

    /** The events stuck by {@link #holdNext()}. */
    public List<E> held() {
        return held.stream().map(Message::payload).toList();
    }

    private boolean hasDeliverable() {
        Set<String> heldKeys = heldKeys();
        return pending.stream().anyMatch(message -> !heldKeys.contains(message.key()));
    }

    private Message<E> peekNext() {
        Set<String> heldKeys = heldKeys();
        return pending.stream()
                .filter(message -> !heldKeys.contains(message.key()))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("nothing deliverable is waiting"));
    }

    private Message<E> takeNextDeliverable() {
        Set<String> heldKeys = heldKeys();
        for (Iterator<Message<E>> it = pending.iterator(); it.hasNext(); ) {
            Message<E> message = it.next();
            if (!heldKeys.contains(message.key())) {
                it.remove();
                return message;
            }
        }
        throw new IllegalStateException("nothing deliverable is waiting");
    }

    private Set<String> heldKeys() {
        Set<String> keys = new LinkedHashSet<>();
        held.forEach(message -> keys.add(message.key()));
        return keys;
    }
}
