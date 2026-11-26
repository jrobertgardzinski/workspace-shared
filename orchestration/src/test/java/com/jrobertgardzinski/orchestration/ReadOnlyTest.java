package com.jrobertgardzinski.orchestration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ReadOnlyTest {

    private final RecordingTransactions transactions = new RecordingTransactions();

    @Test
    @DisplayName("the scenario runs inside a read-only transaction")
    void runs_inside_a_read_only_transaction() {
        boolean[] seenReadOnly = new boolean[1];

        Scenarios.<String, String>readOnly(input -> {
            seenReadOnly[0] = transactions.readOnly();
            return input;
        }).run(transactions, "cat");

        assertThat(seenReadOnly[0]).isTrue();
        assertThat(transactions.log).containsExactly("begin read-only", "commit");
    }
}
