package com.jrobertgardzinski.orchestration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TransactionLinkTest {

    private final RecordingTransactions transactions = new RecordingTransactions();
    private final TransactionLink link = new TransactionLink(transactions);

    @Test
    @DisplayName("an AllOrNothing runs inside one read-write transaction")
    void all_or_nothing_runs_inside_a_transaction() {
        boolean[] seenOpen = new boolean[1];

        String answer = link.around(
                Scenarios.allOrNothing(input -> input),
                () -> {
                    seenOpen[0] = transactions.open() && !transactions.readOnly();
                    return "done";
                });

        assertThat(answer).isEqualTo("done");
        assertThat(seenOpen[0]).isTrue();
        assertThat(transactions.log).containsExactly("begin", "commit");
    }

    @Test
    @DisplayName("a ReadOnly runs inside a read-only transaction")
    void read_only_runs_inside_a_read_only_transaction() {
        boolean[] seenReadOnly = new boolean[1];

        link.around(
                Scenarios.readOnly(input -> input),
                () -> seenReadOnly[0] = transactions.readOnly());

        assertThat(seenReadOnly[0]).isTrue();
        assertThat(transactions.log).containsExactly("begin read-only", "commit");
    }

    @Test
    @DisplayName("a StepByStep runs outside any transaction, so each of its steps commits alone")
    void step_by_step_runs_outside_any_transaction() {
        boolean[] seenOpen = new boolean[1];

        link.around(
                Scenarios.stepByStep(input -> input),
                () -> {
                    seenOpen[0] = transactions.open();
                    transactions.inTransaction(() -> "step 1");
                    transactions.inTransaction(() -> "step 2");
                    return "done";
                });

        assertThat(seenOpen[0]).isFalse();
        assertThat(transactions.log).containsExactly("begin", "commit", "begin", "commit");
    }

    @Test
    @DisplayName("a failure inside rolls the transaction back and goes on unchanged")
    void a_failure_rolls_back_and_goes_on() {
        IllegalStateException failure = new IllegalStateException("tags could not be saved");

        assertThatThrownBy(() -> link.around(
                Scenarios.allOrNothing(input -> input),
                () -> {
                    throw failure;
                }))
                .isSameAs(failure);
        assertThat(transactions.log).containsExactly("begin", "rollback");
    }
}
