package com.jrobertgardzinski.persistence;

import com.jrobertgardzinski.orchestration.once.Inbox;
import io.micronaut.context.annotation.Requires;
import io.micronaut.scheduling.annotation.Scheduled;
import jakarta.inject.Singleton;

import javax.sql.DataSource;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The runner's {@link Inbox} where no datasource is configured: the twin of
 * {@link JdbcProcessedOutcomes}, remembering an outcome for as long as its table does.
 *
 * <p>One difference the twin cannot help: with no transaction to roll back, a step that failed
 * keeps its note, so its next delivery is skipped instead of run again. Every other in-memory store
 * on this path shares it.
 */
@Singleton
@Requires(missingBeans = DataSource.class)
class InMemoryProcessedOutcomes implements Inbox {

    private final Map<String, Instant> handled = new ConcurrentHashMap<>();
    private final Clock clock;

    InMemoryProcessedOutcomes(Clock clock) {
        this.clock = clock;
    }

    @Override
    public boolean firstDelivery(String messageId) {
        return handled.putIfAbsent(messageId, clock.instant()) == null;
    }

    @Scheduled(fixedDelay = "6h", initialDelay = "10m")
    void forgetOldOutcomes() {
        Instant cutoff = clock.instant().minus(JdbcProcessedOutcomes.REMEMBERED_FOR);
        handled.values().removeIf(at -> at.isBefore(cutoff));
    }
}
