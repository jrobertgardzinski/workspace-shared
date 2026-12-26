package com.jrobertgardzinski.orchestration;

import com.jrobertgardzinski.orchestration.listener.OrchestrationListener;
import com.jrobertgardzinski.orchestration.transaction.VersionConflict;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The door as a whole: the kind keeps its promise inside, the listener hears it outside. */
class OrchestrationRunnerTest {

    private final RecordingTransactions transactions = new RecordingTransactions();
    private final List<OrchestrationListener.Run> runs = new ArrayList<>();
    private final Set<String> noted = new HashSet<>();
    private final OrchestrationRunner runner = new OrchestrationRunner(
            transactions,
            runs::add,
            messageId -> {
                transactions.log.add(transactions.open() ? "noted inside" : "noted outside");
                return noted.add(messageId);
            });

    @Test
    @DisplayName("an AllOrNothing goes through the engine, and the listener hears it")
    void all_or_nothing_goes_through_the_engine() {
        Scenarios.PublishMeme.Result answer = runner.run(new Scenarios.PublishMeme(), "cat");

        assertThat(answer).isEqualTo(new Scenarios.PublishMeme.Result.Published("meme-cat"));
        assertThat(transactions.log).containsExactly("begin", "commit");
        assertThat(runs).extracting(OrchestrationListener.Run::result).containsExactly("Published");
    }

    @Test
    @DisplayName("a StepByStep does not go through the engine")
    void step_by_step_does_not_go_through_the_engine() {
        String answer = runner.run(Scenarios.stepByStep(input -> input + " uploaded"), "cat");

        assertThat(answer).isEqualTo("cat uploaded");
        assertThat(transactions.log).isEmpty();
        assertThat(runs).extracting(OrchestrationListener.Run::kind)
                .containsExactly("StepByStep");
    }

    @Test
    @DisplayName("a ReadOnly goes through the engine's read-only door")
    void read_only_goes_through_a_read_only_transaction() {
        runner.run(Scenarios.readOnly(input -> input), "cat");

        assertThat(transactions.log).containsExactly("begin read-only", "commit");
    }

    @Test
    @DisplayName("every attempt after a lost race is a fresh transaction, and the listener hears one run")
    void each_attempt_is_a_fresh_transaction() {
        int[] attempts = new int[1];

        String answer = runner.run(
                Scenarios.allOrNothing(input -> {
                    if (++attempts[0] < 3) {
                        throw new VersionConflict("lost race " + attempts[0]);
                    }
                    return "won";
                }),
                "cat");

        assertThat(answer).isEqualTo("won");
        assertThat(transactions.log)
                .containsExactly("begin", "rollback", "begin", "rollback", "begin", "commit");
        assertThat(runs).singleElement().extracting(OrchestrationListener.Run::failed).isEqualTo(false);
    }

    @Test
    @DisplayName("a message's step runs once: the inbox note is taken inside the step's transaction")
    void a_message_runs_its_step_once() {
        int[] steps = new int[1];
        AllOrNothing<String, Integer> moderate = Scenarios.allOrNothing(memeId -> ++steps[0]);

        OrchestrationRunner.Delivery<Integer> first = runner.runOnce("message-1", moderate, "meme-1");
        OrchestrationRunner.Delivery<Integer> second = runner.runOnce("message-1", moderate, "meme-1");

        assertThat(first).isEqualTo(new OrchestrationRunner.Delivery.Handled<>(1));
        assertThat(second).isEqualTo(new OrchestrationRunner.Delivery.Duplicate<Integer>());
        assertThat(steps[0]).isEqualTo(1);
        assertThat(transactions.log).containsExactly(
                "begin", "noted inside", "commit",
                "begin", "noted inside", "commit");
        assertThat(runs).extracting(OrchestrationListener.Run::result)
                .containsExactly("Integer", "Duplicate");
    }

    @Test
    @DisplayName("a step that fails gives way to the fallback, in a transaction of its own")
    void a_failed_step_gives_way_to_the_fallback() {
        IllegalStateException failure = new IllegalStateException("cannot");
        List<String> kept = new ArrayList<>();

        OrchestrationRunner.Attempt<String> attempt = runner.runOnceOrElse("message-1",
                Scenarios.<String, String>allOrNothing(input -> {
                    noted.clear();   // what the rollback does to a real inbox
                    throw failure;
                }), "account",
                Scenarios.<String, Boolean>allOrNothing(kept::add), "account");

        assertThat(attempt).isEqualTo(new OrchestrationRunner.Attempt.FellBack<>(failure));
        assertThat(kept).containsExactly("account");
        assertThat(transactions.log).containsExactly(
                "begin", "noted inside", "rollback",
                "begin", "noted inside", "commit");
    }

    @Test
    @DisplayName("a step that commits leaves the fallback alone")
    void a_step_that_commits_needs_no_fallback() {
        List<String> kept = new ArrayList<>();

        OrchestrationRunner.Attempt<String> attempt = runner.runOnceOrElse("message-1",
                Scenarios.<String, String>allOrNothing(input -> input + " deleted"), "account",
                Scenarios.<String, Boolean>allOrNothing(kept::add), "account");

        assertThat(attempt).isEqualTo(new OrchestrationRunner.Attempt.Succeeded<>(
                new OrchestrationRunner.Delivery.Handled<>("account deleted")));
        assertThat(kept).isEmpty();
    }

    @Test
    @DisplayName("a runner built without an inbox refuses to run a message's step once")
    void without_an_inbox_run_once_is_a_wiring_mistake() {
        OrchestrationRunner plain = new OrchestrationRunner(transactions);

        assertThatThrownBy(() -> plain.runOnce("message-1", Scenarios.allOrNothing(input -> input), "x"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("message-1");
        assertThat(transactions.log).containsExactly("begin", "rollback");
    }

    @Test
    @DisplayName("the name is the class's simple name, or its full name for an anonymous one")
    void name() {
        assertThat(new Scenarios.PublishMeme().name()).isEqualTo("PublishMeme");
        assertThat(Scenarios.readOnly(input -> input).name()).contains("Scenarios");
    }
}
