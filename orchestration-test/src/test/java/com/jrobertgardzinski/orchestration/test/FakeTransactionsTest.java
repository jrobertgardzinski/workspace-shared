package com.jrobertgardzinski.orchestration.test;

import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;
import com.jrobertgardzinski.orchestration.test.database.InMemoryTable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FakeTransactionsTest {

    private final FakeTransactions transactions = new FakeTransactions();
    private final InMemoryTable<String, String> rows = new InMemoryTable<>(transactions);

    @Test
    @DisplayName("a nested call joins the open transaction: one commit, and a failure inside takes both back")
    void a_nested_call_joins() {
        transactions.inTransaction(() -> {
            rows.put("a", "outer");
            return transactions.inTransaction(() -> {
                rows.put("b", "inner");
                return null;
            });
        });
        assertThat(transactions.commits()).isEqualTo(1);

        assertThatThrownBy(() -> transactions.inTransaction(() -> {
            rows.put("c", "outer");
            return transactions.inTransaction(() -> {
                throw new IllegalStateException("inner failed");
            });
        })).isInstanceOf(IllegalStateException.class);

        assertThat(rows.snapshot()).isEqualTo(Map.of("a", "outer", "b", "inner"));
    }

    @Test
    @DisplayName("a rollback puts the store back as it was when the transaction opened (Memento)")
    void a_rollback_restores_the_store() {
        rows.put("a", "kept");

        assertThatThrownBy(() -> transactions.inTransaction(() -> {
            rows.put("a", "changed");
            rows.remove("a");
            rows.put("b", "added");
            throw new IllegalStateException("tags could not be saved");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(rows.snapshot()).isEqualTo(Map.of("a", "kept"));
    }

    @Test
    @DisplayName("failBeforeCommit breaks the next transaction after its work, and takes the work back")
    void fail_before_commit() {
        transactions.failBeforeCommit();

        assertThatThrownBy(() -> transactions.inTransaction(() -> {
            rows.put("a", "lost");
            return null;
        })).isInstanceOf(FakeTransactions.InjectedFailure.class);

        assertThat(rows.snapshot()).isEmpty();
        assertThat(transactions.commits()).isZero();
        transactions.inTransaction(() -> "the next one is not broken");
    }

    @Test
    @DisplayName("failAfterCommit(2) lets the second transaction commit, then throws")
    void fail_after_commit() {
        transactions.failAfterCommit(2);

        transactions.inTransaction(() -> {
            rows.put("step", "1");
            return null;
        });
        assertThatThrownBy(() -> transactions.inTransaction(() -> {
            rows.put("step", "2");
            return null;
        })).isInstanceOf(FakeTransactions.InjectedFailure.class);

        assertThat(rows.snapshot()).isEqualTo(Map.of("step", "2"));
        assertThat(transactions.commits()).isEqualTo(2);
    }

    @Test
    @DisplayName("inside a read-only transaction a write is refused")
    void read_only_refuses_writes() {
        assertThatThrownBy(() -> transactions.inReadOnlyTransaction(() -> {
            rows.put("a", "sneaky");
            return null;
        })).isInstanceOf(FakeTransactions.WriteInReadOnlyTransaction.class);

        assertThat(rows.snapshot()).isEmpty();
    }

    @Test
    @DisplayName("repeatEachTransaction runs a read-write transaction's work twice, each in its own commit")
    void repeat_each_transaction() {
        int[] runs = new int[1];
        transactions.repeatEachTransaction();

        String answer = transactions.inTransaction(() -> "run " + ++runs[0]);
        transactions.inReadOnlyTransaction(() -> runs[0]);

        assertThat(answer).isEqualTo("run 1");
        assertThat(runs[0]).isEqualTo(2);
        assertThat(transactions.commits()).isEqualTo(3);
    }
}
