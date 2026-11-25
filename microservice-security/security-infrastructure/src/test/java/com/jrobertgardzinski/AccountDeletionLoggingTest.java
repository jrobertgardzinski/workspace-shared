package com.jrobertgardzinski;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.security.application.TransactionBoundary;
import com.jrobertgardzinski.security.application.account.AccountDeletionService;
import com.jrobertgardzinski.security.config.account.AccountDeletionConfig;
import com.jrobertgardzinski.security.domain.repository.UserRepository;
import com.jrobertgardzinski.security.domain.vo.AccountClosure;
import com.jrobertgardzinski.security.system.account.AccountDeletionSaga;
import com.jrobertgardzinski.security.system.account.AccountDeletionSagaStore;
import com.jrobertgardzinski.security.system.account.ClosureAnnouncer;
import com.jrobertgardzinski.security.system.account.DeleteAccount;
import io.micronaut.json.JsonMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The deletion path used to mask the address in its FAILURE branches and print it in full in its
 * SUCCESS branches (poz. 36) — which is the wrong way round twice over: success is the common case,
 * so almost every address ever deleted went to the log whole, and the log outlives the row.
 *
 * <p>Each case here drives one of the three lines that got it wrong. Since the saga became a use
 * case that writes no log at all, each of the three is written by whoever CALLED the step: the
 * Kafka listener, the timeout sweep and the port's adapter. So each case goes in through that
 * caller and listens on its logger.
 */
class AccountDeletionLoggingTest {

    private static final String EMAIL = "victim@example.com";
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-07-30T12:00:00Z"), ZoneOffset.UTC);
    private static final TransactionBoundary PASS_THROUGH = new TransactionBoundary() {
        @Override
        public <T> T execute(Supplier<T> work) {
            return work.get();
        }
    };

    private final List<Logger> loggers = List.of(
            (Logger) LoggerFactory.getLogger(OffboardingOutcomeListener.class),
            (Logger) LoggerFactory.getLogger(AccountDeletionTimeouts.class),
            (Logger) LoggerFactory.getLogger(AccountDeletionOrchestrator.class));
    private final ListAppender<ILoggingEvent> captured = new ListAppender<>();

    @BeforeEach
    void attachAppender() {
        captured.start();
        loggers.forEach(logger -> logger.addAppender(captured));
    }

    @AfterEach
    void detachAppender() {
        loggers.forEach(logger -> logger.detachAppender(captured));
        captured.stop();
    }

    @Test
    @DisplayName("the completed-deletion line carries a masked address")
    void completingADeletionDoesNotLogTheAddress() {
        AccountDeletionService accountDeletionService = mock(AccountDeletionService.class);
        when(accountDeletionService.completePurge(any(), any()))
                .thenReturn(new AccountDeletionSaga.Completion.Completed());

        new OffboardingOutcomeListener(accountDeletionService, PASS_THROUGH, JsonMapper.createDefault(),
                (outcomeId, outcomeType, at) -> true, CLOCK)
                .handle("{\"id\":\"" + UUID.randomUUID() + "\",\"type\":\"PORTAL_CONTENT_PURGED\","
                        + "\"email\":\"" + EMAIL + "\",\"sagaId\":\"" + UUID.randomUUID() + "\"}");

        assertMasked("account deletion completed");
    }

    @Test
    @DisplayName("the overdue-compensation line carries a masked address")
    void compensatingAnOverdueDeletionDoesNotLogTheAddress() {
        AccountDeletionService accountDeletionService = mock(AccountDeletionService.class);
        when(accountDeletionService.compensateOverdue()).thenReturn(List.of(EMAIL));

        new AccountDeletionTimeouts(accountDeletionService, PASS_THROUGH,
                new AccountDeletionConfig(Duration.ofMinutes(5), true)).tick();

        assertMasked("no portal outcome in");
    }

    @Test
    @DisplayName("the identity-only immediate deletion line carries a masked address")
    void deletingImmediatelyDoesNotLogTheAddress() {
        AccountDeletionSaga identityOnly = new AccountDeletionSaga(
                mock(AccountDeletionSagaStore.class), mock(ClosureAnnouncer.class),
                mock(DeleteAccount.class), mock(UserRepository.class),
                new AccountDeletionConfig(Duration.ofMinutes(5), false), CLOCK);

        new AccountDeletionOrchestrator(identityOnly)
                .begin(AccountClosure.requestedByOwner(Email.of(EMAIL)));

        assertMasked("account deleted immediately");
    }

    /** The line this case is about was written, names its subject masked, and nothing printed it whole. */
    private void assertMasked(String theLine) {
        String lines = captured.list.stream()
                .map(ILoggingEvent::getFormattedMessage)
                .reduce((a, b) -> a + " | " + b)
                .orElseThrow(() -> new AssertionError("nothing was logged at all"));
        assertTrue(lines.contains(theLine), "the line under test was not written: " + lines);
        assertFalse(lines.contains(EMAIL), "the full address reached the log: " + lines);
        assertTrue(lines.contains("vi***@example.com"),
                "the line must still name the subject, masked: " + lines);
    }
}
