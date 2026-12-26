package com.jrobertgardzinski.security.domain.repository;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;
import com.jrobertgardzinski.orchestration.test.database.InMemoryTable;
import com.jrobertgardzinski.security.domain.entity.SessionTokens;
import com.jrobertgardzinski.security.domain.vo.AccessGrant;
import com.jrobertgardzinski.security.domain.vo.SessionFamily;
import com.jrobertgardzinski.security.domain.vo.SessionStatus;
import com.jrobertgardzinski.security.domain.vo.StoredSession;
import com.jrobertgardzinski.security.domain.vo.token.AccessToken;
import com.jrobertgardzinski.security.domain.vo.token.RefreshToken;

import java.util.Optional;
import java.util.function.Predicate;

/**
 * In-memory sessions keyed by refresh token (raw, since this is test support). Tracks lineage and
 * status so the use case can rotate and detect refresh-token reuse.
 *
 * <p>It rolls back with the database it is given: its rows lie in an {@link InMemoryTable}.
 */
public final class FakeSessionRepository implements SessionRepository {

    private record Row(SessionTokens tokens, SessionFamily family, SessionStatus status,
                       java.time.LocalDateTime familyStartedAt) {

        String key() {
            return tokens.refreshToken().value();
        }
    }

    private final InMemoryTable<String, Row> byRefreshToken;

    /**
     * The scenarios' clock, because {@link #listActiveSessions} is answerable only against one.
     * A double that ignores expiry would let a feature file describe behaviour neither production
     * adapter has — which is the one thing a double must never do.
     */
    private final java.time.Clock clock;

    public FakeSessionRepository(FakeTransactions database, java.time.Clock clock) {
        this.byRefreshToken = new InMemoryTable<>(database);
        this.clock = clock;
    }

    public FakeSessionRepository(java.time.Clock clock) {
        this(new FakeTransactions(), clock);
    }

    /** Test seam: seed a stored active session in its own family. */
    public void store(SessionTokens session) {
        create(session, SessionFamily.start());
    }

    @Override
    public SessionTokens create(SessionTokens sessionTokens, SessionFamily family) {
        // a successor inherits the lineage's start, exactly as the table does
        java.time.LocalDateTime familyStartedAt = byRefreshToken.all().stream()
                .filter(row -> row.family().equals(family))
                .map(Row::familyStartedAt)
                .min(java.time.LocalDateTime::compareTo)
                .orElseGet(() -> java.time.LocalDateTime.now(clock));
        byRefreshToken.put(sessionTokens.refreshToken().value(),
                new Row(sessionTokens, family, SessionStatus.ACTIVE, familyStartedAt));
        return sessionTokens;
    }

    @Override
    public Optional<StoredSession> findByRefreshToken(RefreshToken refreshToken) {
        return byRefreshToken.find(refreshToken.value())
                .map(row -> new StoredSession(
                        row.tokens().email(), row.tokens().refreshTokenExpiration(), row.family(), row.status(),
                        row.familyStartedAt()));
    }

    @Override
    public Optional<AccessGrant> findByAccessToken(AccessToken accessToken) {
        return byRefreshToken.all().stream()
                .filter(row -> row.tokens().accessToken().equals(accessToken) && row.status() == SessionStatus.ACTIVE)
                .map(row -> new AccessGrant(row.tokens().email(), row.tokens().accessTokenExpiration()))
                .findFirst();
    }

    @Override
    public boolean markRotated(RefreshToken refreshToken) {
        // mirroring the conditional UPDATE the JDBC adapter runs: the flip only happens from
        // ACTIVE, so of two callers only the first can win
        Optional<Row> active = byRefreshToken.find(refreshToken.value())
                .filter(row -> row.status() == SessionStatus.ACTIVE);
        active.ifPresent(row -> byRefreshToken.put(row.key(),
                new Row(row.tokens(), row.family(), SessionStatus.ROTATED, row.familyStartedAt())));
        return active.isPresent();
    }

    @Override
    public void revokeFamily(SessionFamily family) {
        removeIf(row -> row.family().equals(family));
    }

    @Override
    public void revokeAllSessions(Email email) {
        removeIf(row -> row.tokens().email().equals(email));
    }

    /** Active by status AND unexpired by the clock, exactly as both production adapters answer. */
    @Override
    public java.util.List<com.jrobertgardzinski.security.domain.vo.ActiveSession> listActiveSessions(Email email) {
        return byRefreshToken.all().stream()
                .filter(row -> row.tokens().email().equals(email) && row.status() == SessionStatus.ACTIVE
                        && !row.tokens().refreshTokenExpiration().hasExpired(clock))
                .map(row -> new com.jrobertgardzinski.security.domain.vo.ActiveSession(
                        row.family(), row.tokens().refreshTokenExpiration()))
                .toList();
    }

    private void removeIf(Predicate<Row> doomed) {
        byRefreshToken.all().stream().filter(doomed).forEach(row -> byRefreshToken.remove(row.key()));
    }
}
