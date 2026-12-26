package com.jrobertgardzinski;

import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.security.application.account.AccountDeletionService;
import com.jrobertgardzinski.security.orchestration.account.CompensatePurge;
import com.jrobertgardzinski.security.orchestration.account.CompletePurge;

import com.jrobertgardzinski.closure.ClosureMessages;
import io.micronaut.configuration.kafka.annotation.ErrorStrategy;
import io.micronaut.configuration.kafka.annotation.ErrorStrategyValue;
import io.micronaut.configuration.kafka.annotation.KafkaListener;
import io.micronaut.configuration.kafka.annotation.OffsetReset;
import io.micronaut.configuration.kafka.annotation.OffsetStrategy;
import io.micronaut.configuration.kafka.annotation.Topic;
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.json.JsonMapper;
import io.micronaut.messaging.annotation.MessageHeader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

import java.util.Map;
import java.util.Optional;


/**
 * The saga's ear, after the extraction: identity no longer hears three content participants —
 * the portal's orchestrator (microservice-offboarding) collects those and announces ONE outcome
 * on {@code offboarding-events}. PORTAL_CONTENT_PURGED says everything is hidden: the account is
 * deleted for good, or kept when that fails, and the portal hears which, so it destroys the content
 * or gives it back. PORTAL_PURGE_FAILED rolls the lock back and apologises. Everything else on the topic is not
 * ours. Idempotent by way of the claim on the outcome id: each outcome is a scenario the runner
 * starts once per message ({@code CompletePurge}, {@code CompensatePurge}), and its inbox holds the
 * claims.
 *
 * <h2>Why the delivery settings are spelled out</h2>
 * Idempotence protects against processing an outcome TWICE. It says nothing about processing it
 * ZERO times, and the defaults gave exactly that. Without an {@code errorStrategy}, an exception
 * out of {@code handle()} — the transaction rolling back on a momentary database hiccup is the
 * realistic one — was logged, the poll loop moved on, and {@code enable.auto.commit} committed the
 * offset anyway. The record never came back. Nothing else retries it either: the orchestrator's
 * sweeper stops re-announcing once ITS own outbox mark lands, which does not depend on this
 * service having heard anything.
 *
 * <p>The portal waits for this service's answer with the leaver's content hidden. Lose its
 * announcement and nobody answers: {@code compensateOverdue} unlocks the account and sends an apology,
 * and the content stays hidden for good.
 *
 * <p>So: retry with a growing delay, and commit the offset ONLY after the record is through
 * ({@link OffsetStrategy#SYNC} — micronaut's retry strategies are inert while offsets
 * auto-commit). Redelivery is safe by construction: the runner takes the claim on the outcome id
 * inside the same transaction as the work, so a rollback releases it and a replay is a first
 * attempt again.
 *
 * <p><b>What {@code stopOnExhaustedRetry} actually does, corrected.</b> This javadoc said "the
 * container STOPS rather than skips" for half a day, and that is not what happens. In
 * micronaut-kafka 6.1.0 the setting does three things and no more: {@code seek} back to the failed
 * offset, one {@code handleException}, and {@code pause} on that ONE partition. The container keeps
 * running and the poll loop keeps turning; the partition is simply never resumed, because
 * {@code resumeTopicPartitions} skips everything in {@code pauseRequests}.
 *
 * <p>The guarantee that matters survives the correction — the offset is never committed, so a
 * restart replays the record rather than losing it — but the mechanism is a paused partition, not
 * a stopped service, and the difference is what a reader needs to act on. It also means the state
 * is INVISIBLE to anything watching liveness or poll activity, which is why
 * {@link OffboardingListenerHealth} asks {@code isPaused} instead of only reading the poll counter:
 * that lamp reported this service as healthy through exactly this failure until it was corrected.
 */
@KafkaListener(
        groupId = "security",
        offsetReset = OffsetReset.EARLIEST,
        offsetStrategy = OffsetStrategy.SYNC,
        errorStrategy = @ErrorStrategy(
                value = ErrorStrategyValue.RETRY_EXPONENTIALLY_ON_ERROR,
                retryDelay = "1s",
                retryCount = 10,
                stopOnExhaustedRetry = true))
@Requires(notEnv = "test")
class OffboardingOutcomeListener {

    private static final Logger LOG = LoggerFactory.getLogger(OffboardingOutcomeListener.class);

    private final AccountDeletionService accountDeletionService;
    private final JsonMapper json;

    OffboardingOutcomeListener(AccountDeletionService accountDeletionService, JsonMapper json) {
        this.accountDeletionService = accountDeletionService;
        this.json = json;
    }

    @Topic("offboarding-events")
    void fromOffboarding(String payload, @MessageHeader("X-Correlation-Id") @Nullable String cid) {
        if (cid != null) {
            MDC.put("cid", cid);   // continue the trace the originating request started
        }
        try {
            handle(payload);
        } finally {
            MDC.remove("cid");
        }
    }

    /** Package-visible and broker-free, so the contract test drives the real consuming code. */
    void handle(String payload) {
        Map<?, ?> event;
        try {
            event = json.readValue(payload, Map.class);
        } catch (Exception malformed) {
            LOG.warn("dropping malformed offboarding event: {}", payload);
            return;
        }
        String type = String.valueOf(event.get("type"));
        if (!ClosureMessages.PORTAL_CONTENT_PURGED.equals(type)
                && !ClosureMessages.PORTAL_PURGE_FAILED.equals(type)) {
            return;
        }
        Optional<String> email = stated(event, "email");
        Optional<String> outcomeId = stated(event, "id");
        Optional<java.util.UUID> sagaId = sagaOf(event, type, email);
        // the partial-purge disclosure the portal has always sent and nobody read
        Object confirmed = event.get("confirmed");
        java.util.List<String> alreadyPurged = confirmed instanceof java.util.List<?> participants
                ? participants.stream().map(String::valueOf).toList()
                : java.util.List.of();

        // The id, not the e-mail, decides whether this outcome has already been acted on.
        // offboarding derives it from (saga, type) precisely so a re-announcement is byte-identical
        // — "consumers deduplicate on the id", says its own comment — and this service, its only
        // consumer, used to match on the e-mail instead. An e-mail is a person; a person can have
        // two deletion sagas. A re-announced outcome from the first one then closed the second,
        // unblocking an account while the portal was still erasing its content, and the real
        // outcome of the second saga was ignored for having no STARTED saga left to close.
        //
        // That is as far as the claim reaches, and it was once read as reaching further: it tells a
        // SECOND announcement from a first one, and says nothing about WHICH saga the first one
        // belongs to. An outcome of a saga this service already gave up on arrives as a first
        // announcement and is claimed like any other — which is why the saga it names is what
        // settles it.
        if (outcomeId.isEmpty()) {
            // pre-ADR-0004 events and anything hand-published: fall through rather than drop, but
            // say so — an outcome without an id cannot be deduplicated by anyone
            LOG.warn("offboarding outcome {} for {} carries no id; acting on it without"
                    + " duplicate protection", type, masked(email));
            if (ClosureMessages.PORTAL_CONTENT_PURGED.equals(type)) {
                report(email, accountDeletionService.completePurge(sagaId, email));
            } else {
                report(email, accountDeletionService.compensate(sagaId, email), alreadyPurged);
            }
            return;
        }

        Optional<java.util.UUID> portalCase = portalCaseOf(event);
        if (ClosureMessages.PORTAL_CONTENT_PURGED.equals(type) && portalCase.isPresent()) {
            switch (accountDeletionService.deleteOrKeep(outcomeId.get(), portalCase.get(), sagaId, email)) {
                case OrchestrationRunner.Attempt.Succeeded<CompletePurge.Result>(
                        OrchestrationRunner.Delivery.Handled<CompletePurge.Result> handled) ->
                        report(email, handled.answer());
                case OrchestrationRunner.Attempt.Succeeded<CompletePurge.Result>(
                        OrchestrationRunner.Delivery.Duplicate<CompletePurge.Result> _) ->
                        alreadyActedOn(outcomeId.get(), type);
                case OrchestrationRunner.Attempt.FellBack<CompletePurge.Result>(RuntimeException failure) ->
                        LOG.error("the account of {} could not be deleted; it stays, unlocked, and the portal"
                                + " was told to give its content back", masked(email), failure);
            }
        } else if (ClosureMessages.PORTAL_CONTENT_PURGED.equals(type)) {
            switch (accountDeletionService.completePurgeOnce(outcomeId.get(), sagaId, email)) {
                case OrchestrationRunner.Delivery.Handled<CompletePurge.Result> handled ->
                        report(email, handled.answer());
                case OrchestrationRunner.Delivery.Duplicate<CompletePurge.Result> _ ->
                        alreadyActedOn(outcomeId.get(), type);
            }
        } else {
            switch (accountDeletionService.compensateOnce(outcomeId.get(), sagaId, email)) {
                case OrchestrationRunner.Delivery.Handled<CompensatePurge.Result> handled ->
                        report(email, handled.answer(), alreadyPurged);
                case OrchestrationRunner.Delivery.Duplicate<CompensatePurge.Result> _ ->
                        alreadyActedOn(outcomeId.get(), type);
            }
        }
    }

    /** A field as its text; empty when the event carries none, or a blank one. */
    private static Optional<String> stated(Map<?, ?> event, String field) {
        return Optional.ofNullable(event.get(field))
                .map(String::valueOf)
                .filter(text -> !text.isBlank());
    }

    /** The address as a log line may show it. */
    private static String masked(Optional<String> email) {
        return email.map(MaskedEmail::masked).orElse("nobody named");
    }

    private static void alreadyActedOn(String outcomeId, String type) {
        LOG.info("offboarding outcome {} ({}) was already acted on — ignoring the re-announcement",
                outcomeId, type);
    }

    /** What an operator reads about a PORTAL_CONTENT_PURGED outcome, by what it led to. */
    private static void report(Optional<String> email, CompletePurge.Result completion) {
        switch (completion) {
            case CompletePurge.Result.Completed _ ->
                    LOG.info("account deletion completed for {}", masked(email));
            // Two very different reasons for an outcome to settle nothing, and they used to share
            // one INFO line.
            //
            // A duplicate of an outcome already applied is routine. A genuine purge confirmation
            // arriving after we COMPENSATED is not: it means the portal erased the content anyway,
            // after this service had given up, unlocked the account and sent an apology. The user
            // keeps their account and loses every meme, comment and collection they had, and
            // nothing anywhere said so — the whole event was an INFO line nobody greps for.
            case CompletePurge.Result.ContentErasedAfterCompensation _ ->
                    LOG.error("CONTENT ERASED AFTER COMPENSATION for {}: the portal confirmed the purge"
                                    + " after this service had already given up, unlocked the account and"
                                    + " apologised. The account exists; its content does not. This needs"
                                    + " a human — the deletion timeout here and the portal's retry budget"
                                    + " are independent dials in separate repositories.",
                            masked(email));
            // an address nobody can read names no deletion either: the same line, the same shrug
            case CompletePurge.Result.NoRunningDeletion _,
                 CompletePurge.Result.UnreadableEmail _ ->
                    LOG.info("portal-purged outcome for {} matched no running deletion; nothing to delete",
                            masked(email));
        }
    }

    /**
     * The same for PORTAL_PURGE_FAILED, told which participants DID purge before the failure.
     *
     * <p>The portal has always disclosed that list on {@code PORTAL_PURGE_FAILED} — it is the
     * difference between "nothing happened, try again" and "your memes are gone, your comments are
     * not" — and nobody on this side read it. The apology mail says the deletion failed, full stop,
     * while some of the user's content really was erased. Naming the participants in the log is the
     * cheap half of the fix and closes the operator's blind spot; putting it in front of the USER
     * means a new field on the mail request and a wider pact, which belongs with that decision.
     */
    private static void report(Optional<String> email, CompensatePurge.Result compensation,
                               java.util.List<String> alreadyPurged) {
        switch (compensation) {
            case CompensatePurge.Result.Compensated _ -> {
                if (alreadyPurged.isEmpty()) {
                    LOG.warn("account deletion compensated (portal reported a failed purge) for {}",
                            masked(email));
                } else {
                    // The list is who CONFIRMED, and since ADR 0007 that means "reserved", not
                    // "destroyed": a portal participant marks the leaver's content, hides it from
                    // every read and keeps it, and the same capitulation that produced this outcome
                    // commands the restore. So this line no longer cries about content that will
                    // not come back — it says who had it hidden, which is still worth an operator's
                    // eye if the restore itself goes missing. (The old wording — "already erased
                    // this user's content and will not put it back" — was true when the
                    // participants deleted on the first command, and became a lie the day they
                    // stopped. It fired on every compensated saga, so it would have sent someone
                    // hunting a data loss that had not happened.)
                    LOG.warn("account deletion compensated for {}; the portal had already RESERVED the"
                                    + " content at {} and is restoring it — if it does not come back,"
                                    + " that is a portal-side problem, not a lost purge",
                            masked(email), alreadyPurged);
                }
            }
            case CompensatePurge.Result.NoRunningDeletion _,
                 CompensatePurge.Result.UnreadableEmail _ ->
                    LOG.info("purge-failed outcome for {} matched no running deletion; ignoring",
                            masked(email));
        }
    }

    /** The portal's handle on its case, when it waits for an answer; one that is no id gets none. */
    private static Optional<java.util.UUID> portalCaseOf(Map<?, ?> event) {
        return stated(event, ClosureMessages.Field.CASE_ID).flatMap(text -> {
            try {
                return Optional.of(java.util.UUID.fromString(text));
            } catch (IllegalArgumentException notAnId) {
                LOG.warn("the portal's case is not an id ({}); no answer will be sent", text);
                return Optional.empty();
            }
        });
    }

    /**
     * WHICH deletion this outcome settles. The portal echoes security's own saga id back on every
     * outcome for exactly this — an outcome is about one RUN, while the address it carries is a
     * person, and a person can ask to be deleted twice. Settling by address alone meant the late
     * outcome of a saga this service had already compensated closed the NEXT deletion for that
     * person, deleting the account while the portal was still purging for the newer case.
     *
     * <p>The field is optional on the wire: the portal writes it only when the fact it answers
     * carried one, so an older producer, a hand-published event or a saga from before the
     * correlation existed names none. Same call as a missing id — fall through to the address-only
     * match rather than drop an outcome nobody else will resend, and say so.
     */
    private Optional<java.util.UUID> sagaOf(Map<?, ?> event, String type, Optional<String> email) {
        Object sagaId = event.get("sagaId");
        if (sagaId != null) {
            try {
                return Optional.of(java.util.UUID.fromString(String.valueOf(sagaId)));
            } catch (IllegalArgumentException notASagaId) {
                LOG.warn("offboarding outcome {} for {} names a saga that is not an id ({});"
                        + " settling by address instead", type, masked(email), sagaId);
                return Optional.empty();
            }
        }
        LOG.warn("offboarding outcome {} for {} names no saga; settling whichever deletion is"
                + " running for that address", type, masked(email));
        return Optional.empty();
    }
}
