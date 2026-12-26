package com.jrobertgardzinski.orchestration.test.contract;

import com.jrobertgardzinski.orchestration.AllOrNothing;
import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * What every {@link AllOrNothing} must pass. A service's test extends this, builds its world in
 * fields (JUnit builds the test class anew for every test, so every test gets a fresh world) and
 * names the four parts below.
 *
 * <pre>{@code
 * class PublishMemeContractTest extends AllOrNothingContract<PublishMeme.Input, PublishMeme.Result> {
 *     FakeTransactions transactions = new FakeTransactions();
 *     InMemoryTable<String, Meme> memes = new InMemoryTable<>(transactions);
 *     InMemoryOutbox<MemeEvent> outbox = new InMemoryOutbox<>(transactions, new InMemoryBroker<>());
 *     ...
 *     protected Object state() { return List.of(memes.snapshot(), outbox.sent()); }
 * }
 * }</pre>
 */
public abstract class AllOrNothingContract<I, O> {

    /** The engine of this test's world. */
    protected abstract FakeTransactions transactions();

    protected abstract AllOrNothing<I, O> orchestration();

    /** An input the scenario WRITES for: a refusal writes nothing, so it would prove nothing here. */
    protected abstract I input();

    /** A copy of everything the scenario can change: the stores, the outbox, the broker. */
    protected abstract Object state();

    @Test
    @DisplayName("contract: a failure just before the commit leaves stores, outbox and broker as they were")
    void a_failure_before_the_commit_leaves_no_trace() {
        Object before = state();
        transactions().failBeforeCommit();

        assertThatThrownBy(() -> runner().run(orchestration(), input()))
                .isInstanceOf(FakeTransactions.InjectedFailure.class);

        assertThat(state()).isEqualTo(before);
    }

    @Test
    @DisplayName("contract: the input writes something, and all of it commits in ONE transaction")
    void the_scenario_writes_in_one_transaction() {
        Object before = state();
        int commitsBefore = transactions().commits();

        runner().run(orchestration(), input());

        assertThat(state())
                .as("the input must be one the scenario writes for, or the rollback proof above proves nothing")
                .isNotEqualTo(before);
        assertThat(transactions().commits() - commitsBefore).isEqualTo(1);
    }

    private OrchestrationRunner runner() {
        return new OrchestrationRunner(transactions());
    }
}
