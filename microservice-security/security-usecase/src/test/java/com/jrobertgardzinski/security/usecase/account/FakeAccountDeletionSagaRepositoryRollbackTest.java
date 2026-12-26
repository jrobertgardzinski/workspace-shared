package com.jrobertgardzinski.security.usecase.account;

import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;
import io.qameta.allure.Epic;
import io.qameta.allure.Feature;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The fake takes its writes back with the database it is given, as the table behind the port does. */
@Epic("Test kit")
@Feature("Fakes roll back")
class FakeAccountDeletionSagaRepositoryRollbackTest {

    private static final String LEAVER = "leaver@example.com";
    private static final Instant STARTED = Instant.parse("2026-11-27T12:00:00Z");

    @Test
    @DisplayName("a transaction that fails leaves the sagas as they were before it")
    void a_failed_transaction_leaves_the_sagas_as_they_were() {
        FakeTransactions database = new FakeTransactions();
        FakeAccountDeletionSagaRepository sagas = new FakeAccountDeletionSagaRepository(database);
        UUID sagaId = UUID.randomUUID();
        sagas.start(sagaId, LEAVER, STARTED);

        assertThatThrownBy(() -> database.inTransaction(() -> {
            assertThat(sagas.compensate(Optional.of(sagaId), LEAVER, STARTED.plusSeconds(60))).isTrue();
            throw new IllegalStateException("the step after it failed");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(sagas.isRunning(LEAVER))
                .as("a saga settled in a transaction that rolled back is still running")
                .isTrue();
        assertThat(sagas.lastSagaWasCompensated(LEAVER)).isFalse();
    }
}
