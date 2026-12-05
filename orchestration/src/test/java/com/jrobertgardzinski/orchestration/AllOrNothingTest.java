package com.jrobertgardzinski.orchestration;

import com.jrobertgardzinski.orchestration.once.Inbox;
import com.jrobertgardzinski.orchestration.transaction.VersionConflict;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AllOrNothingTest {

    private final RecordingTransactions transactions = new RecordingTransactions();

    @Test
    @DisplayName("the scenario runs inside one read-write transaction")
    void runs_inside_one_transaction() {
        boolean[] seenOpen = new boolean[1];

        String answer = Scenarios.<String, String>allOrNothing(input -> {
            seenOpen[0] = transactions.open() && !transactions.readOnly();
            return input + " published";
        }).run(transactions, "cat");

        assertThat(answer).isEqualTo("cat published");
        assertThat(seenOpen[0]).isTrue();
        assertThat(transactions.log).containsExactly("begin", "commit");
    }

    @Test
    @DisplayName("a failure inside rolls the transaction back and goes on unchanged")
    void a_failure_rolls_back_and_goes_on() {
        IllegalStateException failure = new IllegalStateException("tags could not be saved");

        assertThatThrownBy(() -> Scenarios.allOrNothing(input -> {
            throw failure;
        }).run(transactions, "cat"))
                .isSameAs(failure);
        assertThat(transactions.log).containsExactly("begin", "rollback");
    }

    @Test
    @DisplayName("a scenario that lost a race runs again, each time in a fresh transaction, and its next answer stands")
    void a_lost_race_runs_again_in_a_fresh_transaction() {
        int[] attempts = new int[1];

        String answer = losingTimes(2, attempts).run(transactions, "cat");

        assertThat(answer).isEqualTo("won on attempt 3");
        assertThat(transactions.log)
                .containsExactly("begin", "rollback", "begin", "rollback", "begin", "commit");
    }

    @Test
    @DisplayName("past three attempts the conflict is final and goes on")
    void the_conflict_is_final_past_the_limit() {
        int[] attempts = new int[1];

        assertThatThrownBy(() -> losingTimes(3, attempts).run(transactions, "cat"))
                .isInstanceOf(VersionConflict.class);
        assertThat(attempts[0]).isEqualTo(AllOrNothing.ATTEMPTS_ON_CONFLICT);
    }

    @Test
    @DisplayName("any other failure is not a race and is not run again")
    void other_failures_are_not_run_again() {
        int[] attempts = new int[1];

        assertThatThrownBy(() -> Scenarios.allOrNothing(input -> {
            attempts[0]++;
            throw new IllegalStateException("not a race");
        }).run(transactions, "cat"))
                .isInstanceOf(IllegalStateException.class);
        assertThat(attempts[0]).isEqualTo(1);
    }

    @Test
    @DisplayName("a message's step runs once: the inbox note is taken inside the step's transaction")
    void a_message_runs_its_step_once() {
        Set<String> noted = new HashSet<>();
        Inbox inbox = messageId -> {
            transactions.log.add(transactions.open() ? "noted inside" : "noted outside");
            return noted.add(messageId);
        };
        int[] steps = new int[1];
        AllOrNothing<String, Integer> moderate = Scenarios.allOrNothing(memeId -> ++steps[0]);

        OrchestrationRunner.Delivery<Integer> first = moderate.runOnce(transactions, inbox, "message-1", "meme-1");
        OrchestrationRunner.Delivery<Integer> second = moderate.runOnce(transactions, inbox, "message-1", "meme-1");

        assertThat(first).isEqualTo(new OrchestrationRunner.Delivery.Handled<>(1));
        assertThat(second).isEqualTo(new OrchestrationRunner.Delivery.Duplicate<Integer>());
        assertThat(steps[0]).isEqualTo(1);
        assertThat(transactions.log).containsExactly(
                "begin", "noted inside", "commit",
                "begin", "noted inside", "commit");
    }

    private static AllOrNothing<String, String> losingTimes(int losses, int[] attempts) {
        return Scenarios.allOrNothing(input -> {
            attempts[0]++;
            if (attempts[0] <= losses) {
                throw new VersionConflict("the meme changed under attempt " + attempts[0]);
            }
            return "won on attempt " + attempts[0];
        });
    }
}
