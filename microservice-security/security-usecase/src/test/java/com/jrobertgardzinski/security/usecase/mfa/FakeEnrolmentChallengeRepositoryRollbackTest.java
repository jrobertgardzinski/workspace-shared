package com.jrobertgardzinski.security.usecase.mfa;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;
import com.jrobertgardzinski.security.domain.vo.FactorType;
import com.jrobertgardzinski.security.usecase.mfa.EnrolmentChallengeRepository.PendingEnrolment;
import io.qameta.allure.Epic;
import io.qameta.allure.Feature;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The fake takes its writes back with the database it is given, as a store with a table would. */
@Epic("Test kit")
@Feature("Fakes roll back")
class FakeEnrolmentChallengeRepositoryRollbackTest {

    private static final Email USER = Email.of("enrolling@example.com");
    private static final LocalDateTime EXPIRES = LocalDateTime.parse("2026-11-27T12:10:00");

    @Test
    @DisplayName("a transaction that fails leaves the half-finished enrolments as they were before it")
    void a_failed_transaction_leaves_the_enrolments_as_they_were() {
        FakeTransactions database = new FakeTransactions();
        FakeEnrolmentChallengeRepository enrolments = new FakeEnrolmentChallengeRepository(database);
        PendingEnrolment totp = PendingEnrolment.beginning("a-secret", Challenge.secret("hash:123456", EXPIRES));
        enrolments.put(USER, FactorType.TOTP, totp);

        assertThatThrownBy(() -> database.inTransaction(() -> {
            enrolments.put(USER, FactorType.TOTP, totp.afterWrongProof());
            enrolments.put(USER, FactorType.EMAIL_CODE,
                    PendingEnrolment.beginning(USER.value(), Challenge.secret("hash:654321", EXPIRES)));
            throw new IllegalStateException("the step after it failed");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(enrolments.get(USER, FactorType.TOTP))
                .as("a wrong proof counted in a transaction that rolled back was never counted")
                .contains(totp);
        assertThat(enrolments.get(USER, FactorType.EMAIL_CODE)).isEmpty();
    }
}
