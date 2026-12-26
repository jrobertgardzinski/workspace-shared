package com.jrobertgardzinski.security.domain.repository;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;
import com.jrobertgardzinski.security.domain.AccessTokenMintPort;
import com.jrobertgardzinski.security.domain.entity.SessionTokens;
import com.jrobertgardzinski.security.domain.vo.AccessTokenValidityInHours;
import com.jrobertgardzinski.security.domain.vo.RefreshTokenValidityInHours;
import com.jrobertgardzinski.security.domain.vo.SessionStatus;
import com.jrobertgardzinski.security.domain.vo.SessionTokensConfig;
import com.jrobertgardzinski.security.domain.vo.StoredSession;
import io.qameta.allure.Epic;
import io.qameta.allure.Feature;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The fake takes its writes back with the database it is given, as the table behind the port does. */
@Epic("Test kit")
@Feature("Fakes roll back")
class FakeSessionRepositoryRollbackTest {

    private static final Email USER = Email.of("session@example.com");
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-27T12:00:00Z"), ZoneOffset.UTC);

    @Test
    @DisplayName("a transaction that fails leaves the sessions as they were before it")
    void a_failed_transaction_leaves_the_sessions_as_they_were() {
        FakeTransactions database = new FakeTransactions();
        FakeSessionRepository sessions = new FakeSessionRepository(database, CLOCK);
        SessionTokens session = SessionTokens.createFor(USER, new SessionTokensConfig(
                new RefreshTokenValidityInHours(24), new AccessTokenValidityInHours(1)),
                CLOCK, AccessTokenMintPort.RANDOM);
        sessions.store(session);

        assertThatThrownBy(() -> database.inTransaction(() -> {
            assertThat(sessions.markRotated(session.refreshToken())).isTrue();
            sessions.revokeAllSessions(USER);
            throw new IllegalStateException("the step after it failed");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(sessions.findByRefreshToken(session.refreshToken()))
                .as("a rotation in a transaction that rolled back never happened")
                .map(StoredSession::status)
                .contains(SessionStatus.ACTIVE);
        assertThat(sessions.listActiveSessions(USER)).hasSize(1);
    }
}
