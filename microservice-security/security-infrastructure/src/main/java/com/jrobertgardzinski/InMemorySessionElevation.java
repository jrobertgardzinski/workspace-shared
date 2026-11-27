package com.jrobertgardzinski;

import com.jrobertgardzinski.security.domain.vo.StepUpAction;
import com.jrobertgardzinski.security.usecase.mfa.SessionElevation;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.annotation.Value;
import io.micronaut.scheduling.annotation.Scheduled;
import jakarta.inject.Singleton;

import javax.sql.DataSource;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory {@link SessionElevation}, the twin of {@code JdbcSessionElevation} where no database is
 * configured: an access token is "recently re-proven" until a short TTL, and the mark is cleared
 * the first time it is consumed (one-shot).
 *
 * <p>It was the production store until V3. A sensitive action spends its elevation in the same
 * transaction as the change it guards, and a rollback could not give back what this map had
 * removed — the change never happened and the elevation was gone anyway.
 */
@Singleton
@Requires(missingBeans = DataSource.class)
final class InMemorySessionElevation implements SessionElevation {

    private final Map<String, Instant> elevatedUntil = new ConcurrentHashMap<>();
    private final Clock clock;
    private final Duration ttl;

    InMemorySessionElevation(Clock clock,
                             @Value("${security.step-up.ttl-minutes:5}") int ttlMinutes) {
        this.clock = clock;
        this.ttl = Duration.ofMinutes(ttlMinutes);
    }

    @Override
    public void elevate(String accessToken, StepUpAction action) {
        elevatedUntil.put(key(accessToken, action), clock.instant().plus(ttl));
    }

    @Override
    public boolean consume(String accessToken, StepUpAction action) {
        Instant until = elevatedUntil.remove(key(accessToken, action));
        return until != null && clock.instant().isBefore(until);
    }

    /** Token and action together — an elevation for one action never satisfies another (poz. 1). */
    private static String key(String accessToken, StepUpAction action) {
        // NUL separates the two parts: a base64url access token never contains it, so
        // (token, action) pairs cannot collide across a shared token.
        return accessToken + "\u0000" + action.wire();
    }

    /** Drops elevations whose TTL has passed so an unclaimed mark cannot pile up unbounded (poz. 17). */
    @Scheduled(fixedDelay = "1m")
    void evictExpired() {
        Instant now = clock.instant();
        elevatedUntil.values().removeIf(until -> !now.isBefore(until));
    }
}
