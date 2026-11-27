package com.jrobertgardzinski;

import com.jrobertgardzinski.security.domain.entity.EnrolledFactor;
import com.jrobertgardzinski.security.usecase.mfa.SpentTotpSteps;
import io.micronaut.context.annotation.Requires;
import io.micronaut.scheduling.annotation.Scheduled;
import jakarta.inject.Singleton;

import javax.sql.DataSource;
import java.time.Clock;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The highest TOTP step each enrolment has already spent, in memory — the twin of
 * {@code JdbcSpentTotpSteps} where no database is configured. One entry per user who uses TOTP,
 * holding a single number; it is swept of anything older than an hour, because a step that far in
 * the past cannot be replayed anyway (the factor only ever looks one step either side of now). The
 * table drops the same rows on the back of its writes.
 *
 * <p>It was the production store until V3, and memory was the wrong place for it: a restart or a
 * second instance re-opened the replay window, and a rollback of the sign-in that spent a step did
 * not give the step back.
 */
@Singleton
@Requires(missingBeans = DataSource.class)
final class InMemorySpentTotpSteps implements SpentTotpSteps {

    private static final long STEP_SECONDS = 30;
    private static final long KEEP_STEPS = 3600 / STEP_SECONDS;   // an hour's worth

    private final Map<String, Long> highestSpent = new ConcurrentHashMap<>();
    private final Clock clock;

    InMemorySpentTotpSteps(Clock clock) {
        this.clock = clock;
    }

    /**
     * {@code compute}, not get-then-put: two relays of the same code arriving together must not both
     * win. And the verdict is taken INSIDE the function, from what was stored before.
     *
     * <p>It used to be read off the result — "the stored step is now this step" — which is also
     * true when it already WAS this step. The same code presented twice in its 30 seconds was
     * accepted twice, by the store whose one job is to say no the second time; the contract test
     * run against both adapters (SpentTotpStepsContract) is what showed it, because the table's
     * conditional upsert answered no.
     */
    @Override
    public boolean claim(EnrolledFactor enrolment, long step) {
        String key = enrolment.userEmail().value() + "|" + enrolment.type().value();
        boolean[] raised = new boolean[1];
        highestSpent.compute(key, (ignored, previous) -> {
            raised[0] = previous == null || step > previous;
            return raised[0] ? step : previous;
        });
        return raised[0] && isFresh(step);
    }

    /** A step from the future or the distant past is nobody's live code; the factor bounds it anyway. */
    private boolean isFresh(long step) {
        long now = clock.instant().getEpochSecond() / STEP_SECONDS;
        return Math.abs(now - step) <= 1;
    }

    @Scheduled(fixedDelay = "30m")
    void evictOldSteps() {
        long oldest = clock.instant().getEpochSecond() / STEP_SECONDS - KEEP_STEPS;
        highestSpent.values().removeIf(step -> step < oldest);
    }
}
