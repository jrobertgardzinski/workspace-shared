package com.jrobertgardzinski.security.application.verification;

import com.jrobertgardzinski.clock.AdjustableClock;
import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.security.domain.repository.FakeUserRepository;
import com.jrobertgardzinski.security.usecase.throttle.SourceThrottle;
import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;
import com.jrobertgardzinski.security.orchestration.verification.RequestEmailVerification;
import com.jrobertgardzinski.security.usecase.verification.StartEmailVerification;
import com.jrobertgardzinski.security.orchestration.verification.VerifyEmail;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The bridge takes strings and answers in plain values; what it decides on its own is what an
 * unreadable address or token means, and when a source has asked too often.
 */
class VerificationServiceTest {

    private static final String SOURCE = "192.168.0.1";
    private static final String ADDRESS = "user@example.com";

    private final AdjustableClock clock = new AdjustableClock(Instant.parse("2026-06-15T10:00:00Z"), ZoneOffset.UTC);
    private final FakeUserRepository users = new FakeUserRepository(clock);
    /** The raw tokens that were "mailed", in order. */
    private final List<String> mailedTokens = new ArrayList<>();

    private final VerificationService service = service(5);

    private VerificationService service(int maxPerWindow) {
        return new VerificationService(
                new OrchestrationRunner(new FakeTransactions()),
                new RequestEmailVerification(
                        users,
                        new StartEmailVerification(
                                users,
                                (email, token) -> mailedTokens.add(token.value())),
                        new SourceThrottle(maxPerWindow, Duration.ofMinutes(15), clock)),
                new VerifyEmail(users, Duration.ofHours(48), clock));
    }

    @Test
    void the_mailed_token_verifies_the_address_once() {
        assertInstanceOf(RequestEmailVerification.Result.LinkSent.class, service.requestLink(Optional.of(ADDRESS), SOURCE));
        String token = mailedTokens.get(0);

        VerifyEmail.Result.Verified verified = assertInstanceOf(
                VerifyEmail.Result.Verified.class,
                service.verify(Optional.ofNullable(token)));
        assertEquals(ADDRESS, verified.email().value());
        assertTrue(users.isVerified(Email.of(ADDRESS)));

        assertInstanceOf(VerifyEmail.Result.TokenNotFound.class, service.verify(Optional.ofNullable(token)));
    }

    @Test
    void the_outcome_tells_a_verified_address_from_an_unreadable_one() {
        users.markVerified(Email.of(ADDRESS));

        assertInstanceOf(
                RequestEmailVerification.Result.AlreadyVerified.class,
                service.requestLink(Optional.of(ADDRESS), SOURCE));
        assertInstanceOf(
                RequestEmailVerification.Result.UnreadableEmail.class,
                service.requestLink(Optional.of("not-an-address"), SOURCE));
        assertInstanceOf(
                RequestEmailVerification.Result.UnreadableEmail.class,
                service.requestLink(Optional.empty(), SOURCE));

        assertTrue(mailedTokens.isEmpty());
    }

    @Test
    void a_source_that_spent_its_window_is_throttled_and_nothing_is_mailed() {
        VerificationService throttled = service(1);
        throttled.requestLink(Optional.of(ADDRESS), SOURCE);

        assertInstanceOf(
                RequestEmailVerification.Result.Throttled.class,
                throttled.requestLink(Optional.of("another@example.com"), SOURCE));

        assertEquals(1, mailedTokens.size());
    }

    @Test
    void a_source_that_is_not_an_address_is_a_refusal_not_an_exception() {
        assertInstanceOf(
                RequestEmailVerification.Result.UnreadableIpAddress.class,
                service.requestLink(Optional.of(ADDRESS), "not-an-address"));

        assertTrue(mailedTokens.isEmpty());
    }

    @Test
    void a_token_that_cannot_be_constructed_is_unreadable_not_an_exception() {
        assertInstanceOf(VerifyEmail.Result.UnreadableToken.class, service.verify(Optional.empty()));
        assertInstanceOf(VerifyEmail.Result.UnreadableToken.class, service.verify(Optional.of(" ")));
    }
}
