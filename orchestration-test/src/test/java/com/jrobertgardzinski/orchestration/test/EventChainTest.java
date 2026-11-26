package com.jrobertgardzinski.orchestration.test;

import com.jrobertgardzinski.orchestration.OrchestrationListener;
import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.orchestration.test.Memes.Meme;
import com.jrobertgardzinski.orchestration.test.Memes.MemeEvent;
import com.jrobertgardzinski.orchestration.test.Memes.MemeEvent.MemeModerated;
import com.jrobertgardzinski.orchestration.test.Memes.MemeEvent.MemePublished;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Scenarios joined by events, end to end, without Kafka: publication, then moderation started by
 * the event, on the runner with an inbox (todo.md, 2.5 and 6.2).
 */
class EventChainTest {

    private final FakeTransactions transactions = new FakeTransactions();
    private final InMemoryStore<String, Meme> memes = new InMemoryStore<>(transactions);
    private final InMemoryBroker<MemeEvent> broker = new InMemoryBroker<>(MemeEvent::memeId);
    private final InMemoryOutbox<MemeEvent> outbox = new InMemoryOutbox<>(transactions, broker);
    private final InMemoryInbox inbox = new InMemoryInbox(transactions);
    private final OrchestrationRunner runner = new OrchestrationRunner(
            transactions,
            OrchestrationListener.NONE,
            inbox,
            OrchestrationRunner.DEFAULT_ATTEMPTS_ON_CONFLICT);
    private final int[] moderations = new int[1];

    {
        // what the Kafka consumer does in infrastructure: ask the runner for the next scenario
        broker.subscribe(MemePublished.class, message -> {
            moderations[0]++;
            runner.runOnce(message.id(), new Memes.ModerateMeme(memes, outbox), message.payload().memeId());
        });
    }

    @Test
    @DisplayName("after the first scenario the state in between is visible; the event starts the next one")
    void the_state_in_between_is_visible() {
        runner.run(new Memes.PublishMeme(memes, outbox), "meme-1");

        assertThat(memes.find("meme-1")).contains(new Meme("meme-1", "AWAITING_MODERATION"));
        assertThat(broker.pending()).containsExactly(new MemePublished("meme-1"));

        broker.deliverNext();

        assertThat(memes.find("meme-1")).contains(new Meme("meme-1", "MODERATED"));
        assertThat(outbox.sent()).containsExactly(new MemePublished("meme-1"), new MemeModerated("meme-1"));
    }

    @Test
    @DisplayName("the same message delivered twice: the second time the step is skipped")
    void a_duplicate_is_skipped() {
        runner.run(new Memes.PublishMeme(memes, outbox), "meme-1");
        broker.duplicateNext();

        broker.deliverAll();

        assertThat(moderations[0]).as("both deliveries reached the consumer").isEqualTo(2);
        assertThat(outbox.sent()).containsExactly(new MemePublished("meme-1"), new MemeModerated("meme-1"));
    }

    @Test
    @DisplayName("a step that failed is not noted as handled, so the next delivery runs it again")
    void a_failed_step_runs_again() {
        runner.run(new Memes.PublishMeme(memes, outbox), "meme-1");
        transactions.failBeforeCommit();

        assertThatThrownBy(broker::deliverNext).isInstanceOf(FakeTransactions.InjectedFailure.class);
        assertThat(inbox.handled()).isEmpty();
        assertThat(memes.find("meme-1")).contains(new Meme("meme-1", "AWAITING_MODERATION"));

        broker.deliverNext();

        assertThat(inbox.handled()).hasSize(1);
        assertThat(memes.find("meme-1")).contains(new Meme("meme-1", "MODERATED"));
    }
}
