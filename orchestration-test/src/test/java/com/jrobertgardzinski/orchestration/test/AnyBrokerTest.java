package com.jrobertgardzinski.orchestration.test;

import com.jrobertgardzinski.orchestration.AllOrNothing;
import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.orchestration.listener.OrchestrationListener;
import com.jrobertgardzinski.orchestration.test.AnyBroker.Delivery;
import com.jrobertgardzinski.orchestration.test.AnyBroker.Message;
import com.jrobertgardzinski.orchestration.test.AnyBroker.Order;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Each contract over many seeds: what it promises holds in every run, and what it allows happens
 * in some. Then the method itself: a consumer that is wrong for some broker keeping the contract
 * is caught by some seed.
 */
class AnyBrokerTest {

    private static final int SEEDS = 300;

    record Sent(String key, int n) {
    }

    private static final List<Sent> SENT = List.of(
            new Sent("anna", 1), new Sent("bob", 1), new Sent("anna", 2),
            new Sent("bob", 2), new Sent("anna", 3), new Sent("bob", 3));

    /** One run: the broker after every message was sent and delivered. */
    private static AnyBroker<Sent> run(Delivery delivery, Order order, long seed) {
        AnyBroker<Sent> broker = AnyBroker.guaranteeing(delivery, order, Sent::key);
        broker.subscribe(Sent.class, message -> { });
        SENT.forEach(broker::enqueue);
        broker.deliverAll(seed);
        return broker;
    }

    private static List<Sent> payloads(List<Message<Sent>> messages) {
        return messages.stream().map(Message::payload).toList();
    }

    /** Each message's first arrival, in the order they arrived. */
    private static List<Sent> firstArrivals(AnyBroker<Sent> broker) {
        Set<String> seen = new LinkedHashSet<>();
        return broker.delivered().stream().filter(m -> seen.add(m.id())).map(Message::payload).toList();
    }

    private static boolean inOrderWithinEachKey(List<Sent> arrivals) {
        Map<String, Integer> last = new HashMap<>();
        for (Sent sent : arrivals) {
            if (last.getOrDefault(sent.key(), 0) > sent.n()) {
                return false;
            }
            last.put(sent.key(), sent.n());
        }
        return true;
    }

    @Test
    @DisplayName("at least once, per key: nothing is lost, keys keep their order, and some runs bring duplicates")
    void at_least_once_per_key() {
        boolean duplicated = false;
        boolean keysInterleaved = false;
        for (long seed = 0; seed < SEEDS; seed++) {
            AnyBroker<Sent> broker = run(Delivery.AT_LEAST_ONCE, Order.PER_KEY, seed);
            List<Sent> first = firstArrivals(broker);

            assertThat(first).containsExactlyInAnyOrderElementsOf(SENT);
            assertThat(inOrderWithinEachKey(first)).isTrue();
            assertThat(broker.lost()).isEmpty();
            duplicated |= broker.delivered().size() > SENT.size();
            keysInterleaved |= !first.equals(SENT);
        }
        assertThat(duplicated).as("some run delivers a message twice").isTrue();
        assertThat(keysInterleaved).as("some run mixes the keys differently from the sending order").isTrue();
    }

    @Test
    @DisplayName("at most once: nothing comes twice, and some runs lose messages")
    void at_most_once() {
        boolean lostSome = false;
        for (long seed = 0; seed < SEEDS; seed++) {
            AnyBroker<Sent> broker = run(Delivery.AT_MOST_ONCE, Order.NONE, seed);

            assertThat(broker.delivered()).doesNotHaveDuplicates();
            List<Sent> accounted = new ArrayList<>(payloads(broker.delivered()));
            accounted.addAll(payloads(broker.lost()));
            assertThat(accounted).containsExactlyInAnyOrderElementsOf(SENT);
            lostSome |= !broker.lost().isEmpty();
        }
        assertThat(lostSome).isTrue();
    }

    @Test
    @DisplayName("exactly once, total order: every run is the sending order, once each")
    void exactly_once_in_total_order() {
        for (long seed = 0; seed < SEEDS; seed++) {
            assertThat(payloads(run(Delivery.EXACTLY_ONCE, Order.TOTAL, seed).delivered())).isEqualTo(SENT);
        }
    }

    @Test
    @DisplayName("no order: some run brings a key's later message before its earlier one")
    void no_order() {
        boolean reordered = LongStream.range(0, SEEDS)
                .anyMatch(seed -> !inOrderWithinEachKey(firstArrivals(run(Delivery.EXACTLY_ONCE, Order.NONE, seed))));
        assertThat(reordered).isTrue();
    }

    @Test
    @DisplayName("the same seed, the same run")
    void a_seed_repeats_its_run() {
        assertThat(payloads(run(Delivery.AT_LEAST_ONCE, Order.NONE, 42).delivered()))
                .isEqualTo(payloads(run(Delivery.AT_LEAST_ONCE, Order.NONE, 42).delivered()));
    }

    @Test
    @DisplayName("a consumer that throws gets the message again and holds back its key; one that always throws sends it to the dead letters")
    void a_failing_consumer() {
        AnyBroker<Sent> broker = AnyBroker.guaranteeing(Delivery.AT_LEAST_ONCE, Order.PER_KEY, Sent::key);
        int[] failuresLeft = {2};
        List<Sent> handled = new ArrayList<>();
        broker.subscribe(Sent.class, message -> {
            if (message.payload().equals(new Sent("anna", 1)) && failuresLeft[0]-- > 0) {
                throw new IllegalStateException("the database blinked");
            }
            handled.add(message.payload());
        });
        broker.enqueue(new Sent("anna", 1));
        broker.enqueue(new Sent("anna", 2));
        broker.deliverAll(7);
        assertThat(new LinkedHashSet<>(handled)).containsExactly(new Sent("anna", 1), new Sent("anna", 2));

        AnyBroker<Sent> stuck = AnyBroker.guaranteeing(Delivery.AT_LEAST_ONCE, Order.PER_KEY, Sent::key);
        stuck.subscribe(Sent.class, message -> {
            throw new IllegalStateException("never");
        });
        stuck.enqueue(new Sent("anna", 1));
        stuck.deliverAll(7);
        assertThat(payloads(stuck.deadLetters())).containsExactly(new Sent("anna", 1));
        assertThat(stuck.delivered()).isEmpty();
    }

    @Test
    @DisplayName("at most once: a consumer that throws has lost the message")
    void at_most_once_failure_loses_it() {
        AnyBroker<Sent> broker = AnyBroker.guaranteeing(Delivery.AT_MOST_ONCE, Order.NONE, Sent::key);
        broker.subscribe(Sent.class, message -> {
            throw new IllegalStateException("the database blinked");
        });
        broker.enqueue(new Sent("anna", 1));
        broker.deliverAll(1);

        assertThat(payloads(broker.lost())).containsExactly(new Sent("anna", 1));
    }

    /** Adds one to a key's count: the consumer's whole work, in one transaction. */
    static final class Count extends AllOrNothing<String, Void> {

        private final InMemoryTable<String, Integer> counts;

        Count(InMemoryTable<String, Integer> counts) {
            this.counts = counts;
        }

        @Override
        protected Void execute(String key) {
            counts.put(key, counts.find(key).orElse(0) + 1);
            return null;
        }
    }

    /** True when every seed's run counted each message exactly once. */
    private static boolean countsRightInEveryRun(boolean claimTheIdFirst) {
        for (long seed = 0; seed < SEEDS; seed++) {
            FakeTransactions database = new FakeTransactions();
            InMemoryTable<String, Integer> counts = new InMemoryTable<>(database);
            OrchestrationRunner runner = new OrchestrationRunner(
                    database, OrchestrationListener.NONE, new InMemoryInbox(database));
            Count count = new Count(counts);
            AnyBroker<Sent> broker = AnyBroker.guaranteeing(Delivery.AT_LEAST_ONCE, Order.NONE, Sent::key);
            broker.subscribe(Sent.class, message -> {
                if (claimTheIdFirst) {
                    runner.runOnce(message.id(), count, message.payload().key());
                } else {
                    runner.run(count, message.payload().key());
                }
            });
            SENT.forEach(broker::enqueue);
            broker.deliverAll(seed);
            if (!counts.snapshot().equals(Map.of("anna", 3, "bob", 3))) {
                return false;
            }
        }
        return true;
    }

    @Test
    @DisplayName("the method: counting each arrival is wrong for some broker that keeps the contract; claiming the message id first is right for all")
    void the_method() {
        assertThat(countsRightInEveryRun(false)).as("a seed that delivers twice breaks the naive count").isFalse();
        assertThat(countsRightInEveryRun(true)).as("the inbox makes it right under every seed").isTrue();
    }
}
