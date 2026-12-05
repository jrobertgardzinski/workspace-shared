package com.jrobertgardzinski.persistence;

import com.jrobertgardzinski.orchestration.once.Inbox;
import io.micronaut.context.annotation.Requires;
import io.micronaut.scheduling.annotation.Scheduled;
import jakarta.inject.Singleton;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

/**
 * The runner's {@link Inbox}: which offboarding outcomes this service has already acted on, by the
 * id offboarding derived for each.
 *
 * <p>Exists because the producer's identity for an outcome and the consumer's were not the same
 * thing. microservice-offboarding derives an outcome's id from (saga, type) so a re-announcement is
 * byte-identical — "consumers deduplicate on the id", says its own comment — while security matched
 * outcomes to sagas by E-MAIL, which is a person, not a run. A person can have two deletion sagas,
 * and a re-announced outcome from the first one then closes the second.
 *
 * <p>Until 2026-11-26 the listener claimed the id itself, in a transaction it opened around the
 * step, and wrote the outcome's type beside it. The runner does both halves now: it opens the
 * step's transaction and asks here, and the type, which nothing ever read, went with V2.
 */
@Singleton
@Requires(beans = DataSource.class)
class JdbcProcessedOutcomes implements Inbox {

    private static final Logger LOG = LoggerFactory.getLogger(JdbcProcessedOutcomes.class);

    /**
     * How long a claimed outcome is remembered.
     *
     * <p>Long enough to outlive every re-announcement: offboarding's sweeper re-publishes an
     * unmarked outcome every pass, and it only stops when the announcement finally sticks. A week
     * is far past any outage that leaves the mark unwritten, and the table is one short row per
     * completed deletion — the alternative, remembering for ever, is a table nobody prunes.
     */
    static final Duration REMEMBERED_FOR = Duration.ofDays(7);

    private final ProcessedOutcomeJdbcRepository outcomes;
    private final Clock clock;

    JdbcProcessedOutcomes(ProcessedOutcomeJdbcRepository outcomes, Clock clock) {
        this.outcomes = outcomes;
        this.clock = clock;
    }

    /**
     * Claims the outcome's id in the transaction the runner opened for the step, so the claim
     * commits with what the step did, and a rollback releases it for the next delivery.
     */
    @Override
    public boolean firstDelivery(String messageId) {
        return outcomes.claim(messageId,
                LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC)) > 0;
    }

    @Scheduled(fixedDelay = "6h", initialDelay = "10m")
    void forgetOldOutcomes() {
        try {
            int deleted = outcomes.deleteProcessedBefore(
                    LocalDateTime.now(clock).minus(REMEMBERED_FOR));
            if (deleted > 0) {
                LOG.info("forgot {} offboarding outcome(s) older than {}", deleted, REMEMBERED_FOR);
            }
        } catch (RuntimeException reapFailed) {
            // swallowed: a scheduler that stops on a throw would retire retention silently
            LOG.error("could not forget old offboarding outcomes — the rows stay", reapFailed);
        }
    }
}
