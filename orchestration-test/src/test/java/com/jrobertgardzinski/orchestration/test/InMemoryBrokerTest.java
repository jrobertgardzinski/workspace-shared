package com.jrobertgardzinski.orchestration.test;

import com.jrobertgardzinski.orchestration.test.Memes.MemeEvent;
import com.jrobertgardzinski.orchestration.test.Memes.MemeEvent.MemeModerated;
import com.jrobertgardzinski.orchestration.test.Memes.MemeEvent.MemePublished;
import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;
import com.jrobertgardzinski.orchestration.test.messaging.InMemoryBroker;
import com.jrobertgardzinski.orchestration.test.messaging.InMemoryOutbox;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class InMemoryBrokerTest {

    private final FakeTransactions transactions = new FakeTransactions();
    private final InMemoryBroker<MemeEvent> broker = new InMemoryBroker<>();
    private final InMemoryOutbox<MemeEvent> outbox = new InMemoryOutbox<>(transactions, broker);
    private final List<MemePublished> heard = new ArrayList<>();

    {
        broker.subscribe(MemePublished.class, heard::add);
    }

    @Test
    @DisplayName("an event reaches the broker after its commit, and never after a rollback")
    void only_after_the_commit() {
        transactions.inTransaction(() -> {
            outbox.append(new MemePublished("meme-1"));
            assertThat(broker.pending()).as("still inside the transaction").isEmpty();
            return null;
        });
        assertThatThrownBy(() -> transactions.inTransaction(() -> {
            outbox.append(new MemePublished("meme-2"));
            throw new IllegalStateException("rolled back");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(broker.pending()).containsExactly(new MemePublished("meme-1"));
        assertThat(outbox.sent()).containsExactly(new MemePublished("meme-1"));
    }

    @Test
    @DisplayName("events wait until the test moves them, one at a time, to the observers of their type")
    void not_at_once() {
        broker.enqueue(new MemePublished("meme-1"));
        broker.enqueue(new MemeModerated("meme-1"));
        assertThat(heard).isEmpty();

        broker.deliverNext();

        assertThat(heard).containsExactly(new MemePublished("meme-1"));
        assertThat(broker.pending()).containsExactly(new MemeModerated("meme-1"));
    }

    @Test
    @DisplayName("an observer that throws leaves the event at the head of the queue, to come again")
    void a_failed_delivery_comes_again() {
        InMemoryBroker<MemeEvent> failing = new InMemoryBroker<>();
        failing.subscribe(MemePublished.class, event -> {
            throw new IllegalStateException("consumer down");
        });
        failing.enqueue(new MemePublished("meme-1"));

        assertThatThrownBy(failing::deliverNext).isInstanceOf(IllegalStateException.class);

        assertThat(failing.pending()).containsExactly(new MemePublished("meme-1"));
    }
}
