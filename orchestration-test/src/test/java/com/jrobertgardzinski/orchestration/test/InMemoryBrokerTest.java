package com.jrobertgardzinski.orchestration.test;

import com.jrobertgardzinski.orchestration.test.Memes.MemeEvent;
import com.jrobertgardzinski.orchestration.test.Memes.MemeEvent.MemeModerated;
import com.jrobertgardzinski.orchestration.test.Memes.MemeEvent.MemePublished;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class InMemoryBrokerTest {

    private final FakeTransactions transactions = new FakeTransactions();
    private final InMemoryBroker<MemeEvent> broker = new InMemoryBroker<>(MemeEvent::memeId);
    private final InMemoryOutbox<MemeEvent> outbox = new InMemoryOutbox<>(transactions, broker);
    private final List<InMemoryBroker.Message<MemePublished>> heard = new ArrayList<>();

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

        assertThat(heard).extracting(InMemoryBroker.Message::payload).containsExactly(new MemePublished("meme-1"));
        assertThat(broker.pending()).containsExactly(new MemeModerated("meme-1"));
    }

    @Test
    @DisplayName("a duplicate arrives with the same message id")
    void a_duplicate_keeps_its_id() {
        broker.enqueue(new MemePublished("meme-1"));

        broker.duplicateNext();
        broker.deliverAll();

        assertThat(heard).hasSize(2);
        assertThat(heard.get(0).id()).isEqualTo(heard.get(1).id());
    }

    @Test
    @DisplayName("a held event holds back the later events of its key, and only of its key")
    void a_held_event_holds_its_key_back() {
        // "meme-1" and "meme-1-again" share the key "meme-1"
        InMemoryBroker<MemeEvent> keyed = new InMemoryBroker<>(event -> event.memeId().substring(0, 6));
        List<MemeEvent> keyedHeard = new ArrayList<>();
        keyed.subscribe(MemePublished.class, message -> keyedHeard.add(message.payload()));
        keyed.enqueue(new MemePublished("meme-1"));
        keyed.enqueue(new MemePublished("meme-1-again"));
        keyed.enqueue(new MemePublished("meme-2"));

        keyed.holdNext();
        keyed.deliverAll();

        assertThat(keyedHeard).containsExactly(new MemePublished("meme-2"));
        assertThat(keyed.held()).containsExactly(new MemePublished("meme-1"));

        keyed.releaseHeld();
        keyed.deliverAll();

        assertThat(keyedHeard).containsExactly(
                new MemePublished("meme-2"), new MemePublished("meme-1"), new MemePublished("meme-1-again"));
    }

    @Test
    @DisplayName("two events of different keys may swap places; of one key they may not")
    void swapping_respects_one_key() {
        broker.enqueue(new MemePublished("meme-1"));
        broker.enqueue(new MemePublished("meme-2"));
        broker.enqueue(new MemeModerated("meme-2"));

        broker.swapNext();
        assertThat(broker.pending()).containsExactly(
                new MemePublished("meme-2"), new MemePublished("meme-1"), new MemeModerated("meme-2"));

        broker.deliverNext();
        broker.deliverNext();
        assertThatThrownBy(broker::swapNext).isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("an observer that throws leaves the event at the head of the queue, to come again")
    void a_failed_delivery_comes_again() {
        InMemoryBroker<MemeEvent> failing = new InMemoryBroker<>(MemeEvent::memeId);
        failing.subscribe(MemePublished.class, message -> {
            throw new IllegalStateException("consumer down");
        });
        failing.enqueue(new MemePublished("meme-1"));

        assertThatThrownBy(failing::deliverNext).isInstanceOf(IllegalStateException.class);

        assertThat(failing.pending()).containsExactly(new MemePublished("meme-1"));
    }
}
