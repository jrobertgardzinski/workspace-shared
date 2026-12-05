package com.jrobertgardzinski.orchestration;

import com.jrobertgardzinski.orchestration.transaction.VersionConflict;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class StepByStepTest {

    private final RecordingTransactions transactions = new RecordingTransactions();

    @Test
    @DisplayName("the scenario runs outside any transaction, so each of its steps commits alone")
    void runs_outside_any_transaction() {
        boolean[] seenOpen = new boolean[1];

        String answer = Scenarios.<String, String>stepByStep(input -> {
            seenOpen[0] = transactions.open();
            transactions.inTransaction(() -> "step 1");
            transactions.inTransaction(() -> "step 2");
            return input + " uploaded";
        }).run(transactions, "cat");

        assertThat(answer).isEqualTo("cat uploaded");
        assertThat(seenOpen[0]).isFalse();
        assertThat(transactions.log).containsExactly("begin", "commit", "begin", "commit");
    }

    @Test
    @DisplayName("a lost race is never run again: the first steps may have committed")
    void a_lost_race_is_not_run_again() {
        int[] attempts = new int[1];

        assertThatThrownBy(() -> Scenarios.stepByStep(input -> {
            attempts[0]++;
            throw new VersionConflict("the meme changed under step 2");
        }).run(transactions, "cat"))
                .isInstanceOf(VersionConflict.class);
        assertThat(attempts[0]).isEqualTo(1);
    }
}
