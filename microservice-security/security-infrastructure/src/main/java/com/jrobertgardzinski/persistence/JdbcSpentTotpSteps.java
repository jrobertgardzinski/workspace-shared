package com.jrobertgardzinski.persistence;

import com.jrobertgardzinski.security.domain.entity.EnrolledFactor;
import com.jrobertgardzinski.security.usecase.mfa.SpentTotpSteps;
import io.micronaut.context.annotation.Requires;
import jakarta.inject.Singleton;

import javax.sql.DataSource;
import java.time.Clock;

/**
 * Postgres-backed {@link SpentTotpSteps} (V3): the highest TOTP step each factor has spent, one row
 * per factor that has ever been signed in with.
 *
 * <p>In memory a restart re-opened the replay window and a second instance never had it closed:
 * a code spent on one could be spent again on the other for the rest of its 90 seconds. And a
 * sign-in that failed after its code was accepted kept the code spent while the transaction said
 * nothing happened, so the owner's own retry with the same code was refused.
 *
 * <p>The step is claimed before freshness is judged, exactly as the in-memory twin does: a claim
 * outside the ±1-step window still raises the mark and is still refused. The factor only ever
 * claims steps inside that window, so the order changes nothing there; keeping it keeps both
 * adapters answering the same contract.
 */
@Singleton
@Requires(beans = DataSource.class)
final class JdbcSpentTotpSteps implements SpentTotpSteps {

    private static final long STEP_SECONDS = 30;
    private static final long KEEP_STEPS = 3600 / STEP_SECONDS;   // an hour's worth, as the twin keeps

    private final SpentTotpStepJdbcRepository repository;
    private final Clock clock;

    JdbcSpentTotpSteps(SpentTotpStepJdbcRepository repository, Clock clock) {
        this.repository = repository;
        this.clock = clock;
    }

    /** One upsert decides who wins — see {@link SpentTotpStepJdbcRepository#raise}. */
    @Override
    public boolean claim(EnrolledFactor enrolment, long step) {
        boolean raised = repository.raise(
                EnrolledFactorEntity.keyOf(enrolment.userEmail().value(), enrolment.type().value()), step) == 1;
        repository.deleteOlderThan(currentStep() - KEEP_STEPS);
        return raised && Math.abs(currentStep() - step) <= 1;
    }

    private long currentStep() {
        return clock.instant().getEpochSecond() / STEP_SECONDS;
    }
}
