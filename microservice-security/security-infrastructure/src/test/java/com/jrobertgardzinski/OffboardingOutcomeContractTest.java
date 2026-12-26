package com.jrobertgardzinski;

import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.security.application.account.AccountDeletionService;
import com.jrobertgardzinski.security.orchestration.account.CompensatePurge;
import com.jrobertgardzinski.security.orchestration.account.CompletePurge;

import au.com.dius.pact.consumer.MessagePactBuilder;
import au.com.dius.pact.consumer.dsl.PactDslJsonBody;
import au.com.dius.pact.consumer.junit5.PactConsumerTestExt;
import au.com.dius.pact.consumer.junit5.PactTestFor;
import au.com.dius.pact.consumer.junit5.ProviderType;
import au.com.dius.pact.core.model.PactSpecVersion;
import au.com.dius.pact.core.model.annotations.Pact;
import au.com.dius.pact.core.model.messaging.Message;
import au.com.dius.pact.core.model.messaging.MessagePact;
import io.micronaut.json.JsonMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * Identity as the CONSUMER of the portal's single outcome: these pacts state the exact shape of
 * the {@code offboarding-events} announcements this service acts on — proven by driving the real
 * listener with the pact's payload. The generated pact (../pacts, committed) is verified against
 * the portal orchestrator's REAL outcome-building code by its provider test. Only the fields this
 * listener reads are in the contract; the producer may add more.
 *
 * <p>The contract gained {@code id} on 2026-07-29. offboarding has always derived it from
 * (saga, type) so a re-announcement is byte-identical — "consumers deduplicate on the id" says its
 * own comment — but this consumer read only the e-mail, and an e-mail is a person rather than a
 * run. Now that the id decides whether an outcome has already been acted on, security genuinely
 * DEPENDS on it, and a dependency a consumer relies on belongs in the pact where the producer's
 * build can break on it.
 *
 * <p>Since 2026-11-26 the id is the message id the runner's inbox remembers: these tests show the
 * listener hands it on, the same both times for a re-announcement. That the second one is then
 * skipped is the runner's promise, proven in {@code AccountDeletionServiceTest} and the library.
 */
@ExtendWith(PactConsumerTestExt.class)
@PactTestFor(providerName = "microservice-offboarding", providerType = ProviderType.ASYNCH,
        pactVersion = PactSpecVersion.V3)
class OffboardingOutcomeContractTest {

    private final AccountDeletionService accountDeletionService = mock(AccountDeletionService.class);

    private static final String PURGED_ID = "6b1f0e6a-2c1e-4f1a-9a3d-0f5a8c2b7e11";
    private static final UUID PORTAL_CASE = UUID.fromString("3f0c6d1e-52b7-4a86-9d0e-7c1b2a4e8f55");
    private static final String FAILED_ID = "9d2c4b8e-7a10-4c33-8e21-3b6f5d9a0c42";

    @org.junit.jupiter.api.BeforeEach
    void theSagaAnswers() {
        // the listener reports what each step led to, so the steps must answer with something
        org.mockito.Mockito.when(accountDeletionService.deleteOrKeep(any(), any(), any(), any()))
                .thenReturn(new OrchestrationRunner.Attempt.Succeeded<>(
                        new OrchestrationRunner.Delivery.Handled<>(new CompletePurge.Result.Completed())));
        org.mockito.Mockito.when(accountDeletionService.compensateOnce(any(), any(), any()))
                .thenReturn(new OrchestrationRunner.Delivery.Handled<>(new CompensatePurge.Result.Compensated()));
    }

    private final OffboardingOutcomeListener listener = new OffboardingOutcomeListener(
            accountDeletionService,
            JsonMapper.createDefault());

    @Pact(consumer = "microservice-security")
    MessagePact portalPurged(MessagePactBuilder builder) {
        return builder.expectsToReceive("a portal content purged announcement")
                .withContent(new PactDslJsonBody()
                        .uuid("id", PURGED_ID)
                        .stringValue("type", "PORTAL_CONTENT_PURGED")
                        // the portal's own handle: identity's answer, gone or stays, echoes it
                        .uuid("caseId", PORTAL_CASE.toString())
                        .stringType("email", "leaver@example.com"))
                .toPact();
    }

    @Pact(consumer = "microservice-security")
    MessagePact portalPurgeFailed(MessagePactBuilder builder) {
        return builder.expectsToReceive("a portal purge failed announcement")
                .withContent(new PactDslJsonBody()
                        .uuid("id", FAILED_ID)
                        .stringValue("type", "PORTAL_PURGE_FAILED")
                        .stringType("email", "leaver@example.com"))
                .toPact();
    }

    @Test
    @PactTestFor(pactMethod = "portalPurged")
    void thePurgedAnnouncementFinishesTheDeletion(List<Message> messages) {
        listener.handle(messages.get(0).contentsAsString());
        // null: the pact states only the fields this consumer REQUIRES, and the saga id is not one
        // of them — the portal writes it only when the fact it answers carried one. This is the
        // fallback an uncorrelated outcome takes, driven by the contract's own payload.
        verify(accountDeletionService).deleteOrKeep(
                PURGED_ID, PORTAL_CASE, Optional.empty(), Optional.of("leaver@example.com"));
    }

    @Test
    @PactTestFor(pactMethod = "portalPurgeFailed")
    void theFailureAnnouncementRollsTheDeletionBack(List<Message> messages) {
        listener.handle(messages.get(0).contentsAsString());
        verify(accountDeletionService).compensateOnce(FAILED_ID, Optional.empty(), Optional.of("leaver@example.com"));
    }

    @Test
    @PactTestFor(pactMethod = "portalPurged")
    void theSameAnnouncementTwiceIsHandedOnUnderOneId(List<Message> messages) {
        // The sweeper re-publishes an outcome whose first announcement never got its outbox mark,
        // and it does so byte-identically. Acting on it twice used to apply one deletion's verdict
        // twice; the runner's inbox skips the second only because it arrives under the same id.
        // Which saga a verdict applies TO is a separate question, answered by the saga id.
        listener.handle(messages.get(0).contentsAsString());
        listener.handle(messages.get(0).contentsAsString());

        verify(accountDeletionService, org.mockito.Mockito.times(2))
                .deleteOrKeep(PURGED_ID, PORTAL_CASE, Optional.empty(), Optional.of("leaver@example.com"));
        verify(accountDeletionService, org.mockito.Mockito.never()).completePurge(any(), any());
    }
}
