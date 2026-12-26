package com.jrobertgardzinski.security.domain.repository;

import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;
import com.jrobertgardzinski.security.domain.entity.AuthenticationBlock;
import com.jrobertgardzinski.security.domain.vo.IpAddress;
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
class FakeAuthenticationBlockRepositoryRollbackTest {

    private static final Source BLOCKED = Source.of(IpAddress.of("203.0.113.1"));
    private static final Source NEWCOMER = Source.of(IpAddress.of("203.0.113.2"));

    @Test
    @DisplayName("a transaction that fails leaves the blocks as they were before it")
    void a_failed_transaction_leaves_the_blocks_as_they_were() {
        FakeTransactions database = new FakeTransactions();
        FakeAuthenticationBlockRepository blocks = new FakeAuthenticationBlockRepository(database);
        AuthenticationBlock block = blocks.create(
                new AuthenticationBlock(BLOCKED, LocalDateTime.parse("2026-11-27T12:00:00")));

        assertThatThrownBy(() -> database.inTransaction(() -> {
            blocks.removeAllFor(BLOCKED);
            blocks.create(new AuthenticationBlock(NEWCOMER, LocalDateTime.parse("2026-11-27T13:00:00")));
            throw new IllegalStateException("the step after it failed");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(blocks.findBy(BLOCKED)).contains(block);
        assertThat(blocks.findBy(NEWCOMER)).isEmpty();
    }
}
