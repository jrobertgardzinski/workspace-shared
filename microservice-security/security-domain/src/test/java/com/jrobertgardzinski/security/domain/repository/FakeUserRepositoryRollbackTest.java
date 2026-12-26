package com.jrobertgardzinski.security.domain.repository;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;
import com.jrobertgardzinski.password.domain.HashedPassword;
import com.jrobertgardzinski.security.domain.entity.User;
import io.qameta.allure.Epic;
import io.qameta.allure.Feature;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The fake takes its writes back with the database it is given, as the tables behind the port do. */
@Epic("Test kit")
@Feature("Fakes roll back")
class FakeUserRepositoryRollbackTest {

    private static final Email OLD_ADDRESS = Email.of("before@example.com");
    private static final Email NEW_ADDRESS = Email.of("after@example.com");

    @Test
    @DisplayName("a transaction that fails leaves the accounts as they were before it")
    void a_failed_transaction_leaves_the_accounts_as_they_were() {
        FakeTransactions database = new FakeTransactions();
        FakeUserRepository users = new FakeUserRepository(database, Clock.systemUTC());
        User user = users.save(new User(OLD_ADDRESS, new HashedPassword("argon2:old")));
        users.linkFederatedIdentity("google", "subject-1", OLD_ADDRESS);

        assertThatThrownBy(() -> database.inTransaction(() -> {
            users.updateEmail(OLD_ADDRESS, NEW_ADDRESS);
            users.markPendingDeletion(NEW_ADDRESS);
            throw new IllegalStateException("the step after it failed");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(users.findBy(OLD_ADDRESS)).contains(user);
        assertThat(users.findBy(NEW_ADDRESS)).isEmpty();
        assertThat(users.countLinksOf(OLD_ADDRESS))
                .as("the link moved inside the transaction is back on the old address")
                .isEqualTo(1);
        assertThat(users.isPendingDeletion(NEW_ADDRESS)).isFalse();
    }
}
