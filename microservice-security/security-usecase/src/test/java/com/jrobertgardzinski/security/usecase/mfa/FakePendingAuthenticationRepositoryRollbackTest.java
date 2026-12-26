package com.jrobertgardzinski.security.usecase.mfa;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;
import com.jrobertgardzinski.security.domain.entity.EnrolledFactor;
import com.jrobertgardzinski.security.domain.vo.FactorType;
import io.qameta.allure.Epic;
import io.qameta.allure.Feature;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The fake takes its writes back with the database it is given, as a store with a table would. */
@Epic("Test kit")
@Feature("Fakes roll back")
class FakePendingAuthenticationRepositoryRollbackTest {

    private static final Email USER = Email.of("signing-in@example.com");
    private static final LocalDateTime EXPIRES = LocalDateTime.parse("2026-11-27T12:10:00");

    @Test
    @DisplayName("a transaction that fails leaves the open chains as they were before it")
    void a_failed_transaction_leaves_the_chains_as_they_were() {
        FakeTransactions database = new FakeTransactions();
        FakePendingAuthenticationRepository chains = new FakePendingAuthenticationRepository(database);
        PendingAuthentication pending = new PendingAuthentication(USER, Optional.empty(),
                List.of(new EnrolledFactor(USER, FactorType.TOTP, "authenticator app", 0, "a-secret")),
                null, 3, EXPIRES);
        String ticket = chains.open(pending);

        assertThatThrownBy(() -> database.inTransaction(() -> {
            chains.replace(ticket, pending.afterWrongProof());
            chains.close(ticket);
            throw new IllegalStateException("the step after it failed");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(chains.find(ticket))
                .as("a chain closed in a transaction that rolled back is open, with its attempts untouched")
                .contains(pending);
    }
}
