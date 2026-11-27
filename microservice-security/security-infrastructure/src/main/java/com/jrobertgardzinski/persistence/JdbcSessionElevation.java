package com.jrobertgardzinski.persistence;

import com.jrobertgardzinski.TokenHashing;
import com.jrobertgardzinski.security.domain.vo.StepUpAction;
import com.jrobertgardzinski.security.usecase.mfa.SessionElevation;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.annotation.Value;
import jakarta.inject.Singleton;

import javax.sql.DataSource;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

/**
 * Postgres-backed {@link SessionElevation} (V3): the one-shot "recently re-proven" mark as a row,
 * keyed by the SHA-256 of the access token and the action it was proven for.
 *
 * <p>This is the store the move to the database was for. A sensitive action consumes its
 * elevation in the same transaction as the change it guards, and when the elevation lived in a
 * map a rollback could not give it back: {@code SetUserRoles} spent it, the transaction failed,
 * the roles were as before — and the administrator had to step up again for a change that never
 * happened. As a row, the elevation comes back with everything else.
 *
 * <p>The token is never stored, only its digest ({@link TokenHashing}), as in {@code sessions}: a
 * copy of this table must not hand anybody a live session, let alone an elevated one.
 *
 * <p>Times are UTC wall-clock, like every other column of this service, taken from the service's
 * clock rather than the database's, so a test that moves the clock moves the window.
 */
@Singleton
@Requires(beans = DataSource.class)
final class JdbcSessionElevation implements SessionElevation {

    private final SessionElevationJdbcRepository repository;
    private final Clock clock;
    private final Duration ttl;

    JdbcSessionElevation(SessionElevationJdbcRepository repository,
                         Clock clock,
                         @Value("${security.step-up.ttl-minutes:5}") int ttlMinutes) {
        this.repository = repository;
        this.clock = clock;
        this.ttl = Duration.ofMinutes(ttlMinutes);
    }

    @Override
    public void elevate(String accessToken, StepUpAction action) {
        LocalDateTime now = now();
        repository.elevate(keyOf(accessToken, action), now.plus(ttl));
        repository.deleteExpired(now);
    }

    /** One statement, the row lock decides — see {@link SessionElevationJdbcRepository#consumeLive}. */
    @Override
    public boolean consume(String accessToken, StepUpAction action) {
        return repository.consumeLive(keyOf(accessToken, action), now()) == 1;
    }

    /** Token and action together — an elevation for one action never satisfies another (poz. 1). */
    private static String keyOf(String accessToken, StepUpAction action) {
        return SessionElevationEntity.keyOf(TokenHashing.hash(accessToken), action.wire());
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
