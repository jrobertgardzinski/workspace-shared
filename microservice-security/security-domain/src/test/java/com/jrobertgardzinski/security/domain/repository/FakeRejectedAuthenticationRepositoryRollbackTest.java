package com.jrobertgardzinski.security.domain.repository;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;
import com.jrobertgardzinski.security.domain.vo.AttemptedAccount;
import com.jrobertgardzinski.security.domain.vo.FailuresCount;
import com.jrobertgardzinski.security.domain.vo.IpAddress;
import com.jrobertgardzinski.security.domain.vo.LockoutSubject;
import com.jrobertgardzinski.security.domain.vo.RejectedAuthenticationDetails;
import com.jrobertgardzinski.security.domain.vo.Source;
import io.qameta.allure.Epic;
import io.qameta.allure.Feature;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The fake takes its writes back with the database it is given, as the table behind the port does. */
@Epic("Test kit")
@Feature("Fakes roll back")
class FakeRejectedAuthenticationRepositoryRollbackTest {

    private static final LockoutSubject SUBJECT = new LockoutSubject(
            Source.of(IpAddress.of("203.0.113.7")), AttemptedAccount.of(Email.of("victim@example.com")));
    private static final LocalDateTime NOW = LocalDateTime.parse("2026-11-27T12:00:00");

    @Test
    @DisplayName("a transaction that fails leaves the rejected attempts as they were before it")
    void a_failed_transaction_leaves_the_rejections_as_they_were() {
        FakeTransactions database = new FakeTransactions();
        FakeRejectedAuthenticationRepository rejections = new FakeRejectedAuthenticationRepository(database);
        rejections.create(new RejectedAuthenticationDetails(SUBJECT, NOW));

        assertThatThrownBy(() -> database.inTransaction(() -> {
            rejections.create(new RejectedAuthenticationDetails(SUBJECT, NOW.plusSeconds(1)));
            rejections.removeAllFor(SUBJECT);
            throw new IllegalStateException("the step after it failed");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(rejections.countFailuresOnAccount(SUBJECT, NOW.minusHours(1)))
                .as("the attempt recorded before is back, the one recorded inside is gone")
                .isEqualTo(new FailuresCount(1));
    }
}
