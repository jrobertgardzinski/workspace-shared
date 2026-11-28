package com.jrobertgardzinski.orchestration.test;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * A broker known only by what it guarantees: no product, no cluster, no region. Before anybody has
 * chosen Kafka or Redis, and how many clusters in how many regions, the code can only lean on a
 * contract — how often a message arrives ({@link Delivery}) and in what order ({@link Order}) — and
 * every product's quirks (replication, failover, a region falling behind) reach a consumer as one of
 * a few things: a message comes twice, comes late, comes out of order, or does not come.
 *
 * <p>So this broker does exactly those things, as far as its contract lets it, chosen by an
 * adversary ({@link #deliverAll(long)}) that is random but seeded: a run that breaks the code says
 * its seed, and the same seed breaks it again. Test the code against the weakest contract you are
 * willing to accept, over many seeds; whatever broker is chosen later only has to keep that
 * contract.
 *
 * <ul>
 *   <li>{@link Delivery#AT_LEAST_ONCE}: a delivered message may come again, at any later moment,
 *       even after later messages of its key (a consumer that died before acknowledging, a failover
 *       replaying from an older offset). A consumer that throws gets it again; after
 *       {@value #MAX_FAILED_ATTEMPTS} failures it goes to {@link #deadLetters()}.</li>
 *   <li>{@link Delivery#AT_MOST_ONCE}: a message may not come at all, and a consumer that throws
 *       has lost it (acknowledged before handling, a pub/sub with nobody listening).</li>
 *   <li>{@link Delivery#EXACTLY_ONCE}: neither; a consumer that throws gets it again.</li>
 *   <li>{@link Order#TOTAL}: first deliveries in the order the messages were sent;
 *       {@link Order#PER_KEY}: in that order within a key, any order between keys (a partition, a
 *       stream per key); {@link Order#NONE}: any order. A message that a consumer failed on keeps its
 *       place, so under TOTAL and PER_KEY it holds back the ones behind it. A duplicate is not a
 *       first delivery and keeps no order.</li>
 * </ul>
 *
 * <p>Delay needs no knob: anything held back while others go is late, and a broker may hold a
 * message as long as it likes. Events arrive here from an {@link InMemoryOutbox}, after their
 * transaction commits, as from any outbox relay.
 *
 * @param <E> the events, e.g. a service's sealed interface of domain events
 */
public final class AnyBroker<E> implements Broker<E> {

    /** How often a message reaches its consumers. */
    public enum Delivery {
        AT_LEAST_ONCE,
        AT_MOST_ONCE,
        EXACTLY_ONCE
    }

    /** What order first deliveries keep. */
    public enum Order {
        TOTAL,
        PER_KEY,
        NONE
    }

    /** One message: {@code id} is the same on every delivery of it, so an inbox can spot a duplicate. */
    public record Message<E>(String id, String key, E payload) {
    }

    /** A duplicate comes at most this many times more, so a run ends. */
    static final int MAX_EXTRA_DELIVERIES = 2;

    /** Failures of consumers on one message before it is set aside. */
    static final int MAX_FAILED_ATTEMPTS = 5;

    private static final int SANE_LIMIT = 100_000;

    private record Subscription<E, T extends E>(Class<T> type, Consumer<Message<T>> observer) {

        @SuppressWarnings("unchecked")
        void offer(Message<E> message) {
            if (type.isInstance(message.payload())) {
                observer.accept((Message<T>) message);
            }
        }
    }

    /** A message on its way; {@code again} is a duplicate, which keeps no order. */
    private record Waiting<E>(Message<E> message, long sequence, boolean again) {
    }

    private final Delivery delivery;
    private final Order order;
    private final Function<E, String> keyOf;
    private final List<Subscription<E, ?>> subscriptions = new ArrayList<>();
    private final List<Waiting<E>> waiting = new ArrayList<>();
    private final List<Message<E>> delivered = new ArrayList<>();
    private final List<Message<E>> lost = new ArrayList<>();
    private final List<Message<E>> deadLetters = new ArrayList<>();
    private final Map<String, Integer> extraDeliveries = new HashMap<>();
    private final Map<String, Integer> failures = new HashMap<>();
    private long sequence;

    private AnyBroker(Delivery delivery, Order order, Function<E, String> keyOf) {
        this.delivery = delivery;
        this.order = order;
        this.keyOf = keyOf;
    }

    /** @param keyOf the message key, e.g. the aggregate's id: what {@link Order#PER_KEY} keeps in order */
    public static <E> AnyBroker<E> guaranteeing(Delivery delivery, Order order, Function<E, String> keyOf) {
        return new AnyBroker<>(delivery, order, keyOf);
    }

    public <T extends E> void subscribe(Class<T> type, Consumer<Message<T>> observer) {
        subscriptions.add(new Subscription<>(type, observer));
    }

    @Override
    public void enqueue(E event) {
        waiting.add(new Waiting<>(new Message<>("message-" + sequence, keyOf.apply(event), event), sequence, false));
        sequence++;
    }

    /** Delivers until nothing is left, the messages the deliveries caused included, as the seed's adversary chooses. */
    public void deliverAll(long seed) {
        deliverAll(new Random(seed));
    }

    public void deliverAll(Random adversary) {
        for (int steps = 0; !waiting.isEmpty(); steps++) {
            if (steps == SANE_LIMIT) {
                throw new IllegalStateException(SANE_LIMIT + " deliveries and still going: an event loop?");
            }
            deliverOne(adversary);
        }
    }

    /** Every delivery that reached the consumers without one of them throwing, in order, duplicates included. */
    public List<Message<E>> delivered() {
        return List.copyOf(delivered);
    }

    /** What never reached anybody: dropped by an at-most-once broker, or lost with a consumer's failure. */
    public List<Message<E>> lost() {
        return List.copyOf(lost);
    }

    /** What the consumers failed on {@value #MAX_FAILED_ATTEMPTS} times, set aside. */
    public List<Message<E>> deadLetters() {
        return List.copyOf(deadLetters);
    }

    public List<E> pending() {
        return waiting.stream().map(w -> w.message().payload()).toList();
    }

    private void deliverOne(Random adversary) {
        List<Waiting<E>> candidates = deliverable();
        Waiting<E> next = candidates.get(adversary.nextInt(candidates.size()));
        waiting.remove(next);
        Message<E> message = next.message();

        if (delivery == Delivery.AT_MOST_ONCE && adversary.nextInt(4) == 0) {
            lost.add(message);
            return;
        }
        if (!offer(message)) {
            if (delivery == Delivery.AT_MOST_ONCE) {
                lost.add(message);
            } else if (failures.merge(message.id(), 1, Integer::sum) >= MAX_FAILED_ATTEMPTS) {
                deadLetters.add(message);
            } else {
                // it keeps its place: under TOTAL and PER_KEY the ones behind it wait for it
                waiting.add(next);
            }
            return;
        }
        delivered.add(message);
        if (delivery == Delivery.AT_LEAST_ONCE
                && extraDeliveries.getOrDefault(message.id(), 0) < MAX_EXTRA_DELIVERIES
                && adversary.nextInt(3) == 0) {
            extraDeliveries.merge(message.id(), 1, Integer::sum);
            waiting.add(new Waiting<>(message, next.sequence(), true));
        }
    }

    /** False when a consumer threw: the message did not get through. */
    private boolean offer(Message<E> message) {
        try {
            subscriptions.forEach(subscription -> subscription.offer(message));
            return true;
        } catch (RuntimeException consumerFailed) {
            return false;
        }
    }

    /** Duplicates may come any time; a first delivery only when its order lets it. */
    private List<Waiting<E>> deliverable() {
        List<Waiting<E>> candidates = new ArrayList<>(waiting.stream().filter(Waiting::again).toList());
        List<Waiting<E>> first = waiting.stream().filter(w -> !w.again())
                .sorted(Comparator.comparingLong(Waiting::sequence)).toList();
        switch (order) {
            case NONE -> candidates.addAll(first);
            case TOTAL -> first.stream().findFirst().ifPresent(candidates::add);
            case PER_KEY -> {
                Map<String, Waiting<E>> headOfKey = new LinkedHashMap<>();
                first.forEach(w -> headOfKey.putIfAbsent(w.message().key(), w));
                candidates.addAll(headOfKey.values());
            }
        }
        return candidates;
    }
}
