package com.jrobertgardzinski.security.domain.repository;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;
import com.jrobertgardzinski.security.domain.entity.EnrolledFactor;
import com.jrobertgardzinski.security.domain.vo.FactorType;
import io.qameta.allure.Epic;
import io.qameta.allure.Feature;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The fake takes its writes back with the database it is given, as the tables behind the port do. */
@Epic("Test kit")
@Feature("Fakes roll back")
class FakeEnrolledFactorRepositoryRollbackTest {

    private static final Email USER = Email.of("factors@example.com");

    @Test
    @DisplayName("a transaction that fails leaves the factors and the recovery codes as they were before it")
    void a_failed_transaction_leaves_the_factors_as_they_were() {
        FakeTransactions database = new FakeTransactions();
        FakeEnrolledFactorRepository factors = new FakeEnrolledFactorRepository(database);
        EnrolledFactor totp = new EnrolledFactor(USER, FactorType.TOTP, "authenticator app", 0, "a-secret");
        factors.enrol(totp);
        factors.replaceRecoveryCodes(USER, List.of("hash-of-code-1", "hash-of-code-2"));

        assertThatThrownBy(() -> database.inTransaction(() -> {
            factors.enrol(new EnrolledFactor(USER, FactorType.EMAIL_CODE, "mailbox", 1, USER.value()));
            factors.remove(USER, FactorType.TOTP);
            factors.consumeRecoveryCode(USER, "hash-of-code-1");
            throw new IllegalStateException("the step after it failed");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(factors.findByUser(USER)).containsExactly(totp);
        assertThat(factors.unusedRecoveryCodes(USER))
                .as("a code spent in a transaction that rolled back is still unused")
                .isEqualTo(2);
    }
}
