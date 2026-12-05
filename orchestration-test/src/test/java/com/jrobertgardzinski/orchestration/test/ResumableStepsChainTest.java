package com.jrobertgardzinski.orchestration.test;

import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.orchestration.ResumableSteps;
import com.jrobertgardzinski.orchestration.listener.OrchestrationListener;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

/**
 * A {@code StepByStep} at the end of an asynchronous chain, without Kafka but with its troubles: a
 * message starts three steps, the process dies after any commit, the broker delivers the message
 * again. Every step's work lands exactly once, and a message seen through is a duplicate.
 */
class ResumableStepsChainTest {

    /** The message: a meme was submitted, and its publication has three steps. */
    record MemeSubmitted(String memeId) {
    }

    /** One world: its engine, its tables and the broker that keeps delivering. */
    private static final class World {

        final FakeTransactions transactions = new FakeTransactions();
        final InMemoryTable<String, String> titles = new InMemoryTable<>(transactions);
        final InMemoryTable<String, String> memes = new InMemoryTable<>(transactions);
        final InMemoryTable<String, String> feed = new InMemoryTable<>(transactions);
        final InMemoryProgress progress = new InMemoryProgress(transactions);
        final InMemoryBroker<MemeSubmitted> broker = new InMemoryBroker<>(MemeSubmitted::memeId);
        final List<OrchestrationListener.Run> runs = new ArrayList<>();
        final OrchestrationRunner runner = new OrchestrationRunner(
                transactions,
                runs::add,
                messageId -> {
                    throw new AssertionError("a ResumableSteps needs no inbox");
                });
        final List<String> executed = new ArrayList<>();
        boolean feedClosed;

        World() {
            // what the Kafka consumer does in infrastructure: the message is the process
            broker.subscribe(MemeSubmitted.class, message ->
                    runner.runOnce(message.id(), new PublishInSteps(this), message.payload().memeId()));
        }

        boolean allDone() {
            return titles.find("meme-1").isPresent()
                    && memes.find("meme-1").isPresent()
                    && feed.find("meme-1").isPresent();
        }

        boolean noneDone() {
            return titles.all().isEmpty() && memes.all().isEmpty() && feed.all().isEmpty();
        }
    }

    /** Reserve the title, save the meme, put it in the feed: three commits, each one taken back on a closed feed. */
    private static final class PublishInSteps extends ResumableSteps<String> {

        private final World world;

        PublishInSteps(World world) {
            super(world.transactions, world.progress);
            this.world = world;
        }

        @Override
        protected List<Step<String>> steps() {
            return List.of(
                    step("reserve title", world.titles),
                    step("save meme", world.memes),
                    new Step<>() {
                        @Override
                        public void execute(String memeId) throws CannotContinue {
                            if (world.feedClosed) {
                                throw new CannotContinue("the feed is closed");
                            }
                            world.executed.add("put in feed");
                            world.feed.put(memeId, "in the feed");
                        }

                        @Override
                        public void compensate(String memeId) {
                            world.feed.remove(memeId);
                        }
                    });
        }

        private Step<String> step(String name, InMemoryTable<String, String> table) {
            return new Step<>() {
                @Override
                public void execute(String memeId) {
                    world.executed.add(name);
                    table.put(memeId, name);
                }

                @Override
                public void compensate(String memeId) {
                    world.executed.add("undo " + name);
                    table.remove(memeId);
                }
            };
        }
    }

    @Test
    @DisplayName("a clean delivery does every step once")
    void a_clean_delivery_does_every_step() {
        World world = new World();
        world.broker.enqueue(new MemeSubmitted("meme-1"));

        world.broker.deliverAll();

        assertThat(world.allDone()).isTrue();
        assertThat(world.executed).containsExactly("reserve title", "save meme", "put in feed");
    }

    @TestFactory
    @DisplayName("the process dies after any commit; the next delivery goes on, and every step lands once")
    Stream<DynamicTest> a_crash_after_any_commit_is_finished_by_the_next_delivery() {
        World probe = new World();
        probe.broker.enqueue(new MemeSubmitted("meme-1"));
        probe.broker.deliverAll();
        int commits = probe.transactions.commits();

        return IntStream.rangeClosed(1, commits).mapToObj(commit -> dynamicTest(
                "a crash right after commit " + commit + " of " + commits,
                () -> {
                    World world = new World();
                    world.broker.enqueue(new MemeSubmitted("meme-1"));
                    world.transactions.failAfterCommit(commit);

                    assertThatThrownBy(world.broker::deliverNext)
                            .isInstanceOf(FakeTransactions.InjectedFailure.class);
                    assertThat(world.broker.pending()).as("not acknowledged, so delivered again").hasSize(1);

                    world.broker.deliverAll();

                    assertThat(world.allDone()).isTrue();
                    assertThat(world.executed).as("no committed step is done again")
                            .containsExactly("reserve title", "save meme", "put in feed");
                }));
    }

    @Test
    @DisplayName("the same message twice: the second delivery finds the process finished")
    void a_duplicate_of_a_finished_process_is_skipped() {
        World world = new World();
        world.broker.enqueue(new MemeSubmitted("meme-1"));
        world.broker.duplicateNext();

        world.broker.deliverAll();

        assertThat(world.executed).containsExactly("reserve title", "save meme", "put in feed");
        assertThat(world.runs).extracting(OrchestrationListener.Run::result)
                .containsExactly("Completed", "Duplicate");
    }

    @Test
    @DisplayName("a step that cannot go on takes the process back, and a redelivery changes nothing")
    void a_step_that_cannot_go_on_takes_the_process_back() {
        World world = new World();
        world.feedClosed = true;
        world.broker.enqueue(new MemeSubmitted("meme-1"));
        world.broker.duplicateNext();

        world.broker.deliverAll();

        assertThat(world.noneDone()).isTrue();
        assertThat(world.executed).containsExactly(
                "reserve title", "save meme", "undo save meme", "undo reserve title");
        assertThat(world.runs).extracting(OrchestrationListener.Run::result)
                .containsExactly("Undone", "Duplicate");
    }

    @TestFactory
    @DisplayName("the process dies after any commit of a taking-back; the next delivery goes on taking back")
    Stream<DynamicTest> a_crash_while_taking_back_is_finished_by_the_next_delivery() {
        World probe = new World();
        probe.feedClosed = true;
        probe.broker.enqueue(new MemeSubmitted("meme-1"));
        probe.broker.deliverAll();
        int commits = probe.transactions.commits();

        return IntStream.rangeClosed(1, commits).mapToObj(commit -> dynamicTest(
                "a crash right after commit " + commit + " of " + commits,
                () -> {
                    World world = new World();
                    world.feedClosed = true;
                    world.broker.enqueue(new MemeSubmitted("meme-1"));
                    world.transactions.failAfterCommit(commit);

                    assertThatThrownBy(world.broker::deliverNext)
                            .isInstanceOf(FakeTransactions.InjectedFailure.class);
                    world.broker.deliverAll();

                    assertThat(world.noneDone()).isTrue();
                    assertThat(world.executed).as("every step and every compensation once")
                            .containsExactly("reserve title", "save meme", "undo save meme", "undo reserve title");
                }));
    }
}
