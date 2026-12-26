package com.jrobertgardzinski.security.domain.repository;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;
import com.jrobertgardzinski.security.domain.vo.EmailChange;
import com.jrobertgardzinski.security.domain.vo.token.PasswordResetToken;
import com.jrobertgardzinski.security.domain.vo.token.VerificationToken;
import io.qameta.allure.Epic;
import io.qameta.allure.Feature;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The fake takes its writes back with the database it is given, as the tables behind the port do. */
@Epic("Test kit")
@Feature("Fakes roll back")
class FakeMailedLinkRepositoryRollbackTest {

    private static final Email OWNER = Email.of("owner@example.com");
    private static final Email NEW_ADDRESS = Email.of("moved@example.com");

    @Test
    @DisplayName("a transaction that fails leaves the mailed links as they were before it")
    void a_failed_transaction_leaves_the_links_as_they_were() {
        FakeTransactions database = new FakeTransactions();
        FakeMailedLinkRepository links = new FakeMailedLinkRepository(
                database, Clock.fixed(Instant.parse("2026-11-27T12:00:00Z"), ZoneOffset.UTC));
        PasswordResetToken reset = PasswordResetToken.random();
        links.startReset(OWNER, reset);

        assertThatThrownBy(() -> database.inTransaction(() -> {
            assertThat(links.consumeReset(reset)).isPresent();
            links.startChange(new EmailChange(OWNER, NEW_ADDRESS), VerificationToken.random());
            throw new IllegalStateException("the step after it failed");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(links.hasPendingResetFor(OWNER))
                .as("a reset consumed in a transaction that rolled back can still be redeemed")
                .isTrue();
        assertThat(links.hasPendingChangeNaming(NEW_ADDRESS)).isFalse();
    }
}
