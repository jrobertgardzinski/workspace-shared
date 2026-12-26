package com.jrobertgardzinski.security.application.authentication;

import com.jrobertgardzinski.clock.AdjustableClock;
import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.password.domain.PlaintextPassword;
import com.jrobertgardzinski.security.application.feature.support.FakeHashAlgorithm;
import com.jrobertgardzinski.security.config.bruteforce.BruteForceConfig;
import com.jrobertgardzinski.security.config.mfa.ChallengeCodeConfig;
import com.jrobertgardzinski.security.domain.entity.EnrolledFactor;
import com.jrobertgardzinski.security.domain.entity.User;
import com.jrobertgardzinski.security.domain.AccessTokenMintPort;
import com.jrobertgardzinski.security.domain.repository.FakeAuthenticationBlockRepository;
import com.jrobertgardzinski.security.domain.repository.FakeEnrolledFactorRepository;
import com.jrobertgardzinski.security.domain.repository.FakeRejectedAuthenticationRepository;
import com.jrobertgardzinski.security.domain.repository.FakeSessionRepository;
import com.jrobertgardzinski.security.domain.repository.FakeUserRepository;
import com.jrobertgardzinski.security.domain.vo.AccessTokenValidityInHours;
import com.jrobertgardzinski.security.domain.vo.FactorType;
import com.jrobertgardzinski.security.domain.vo.RefreshTokenValidityInHours;
import com.jrobertgardzinski.security.domain.vo.SessionTokensConfig;
import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;
import com.jrobertgardzinski.security.application.feature.support.SignIns;
import com.jrobertgardzinski.security.orchestration.authentication.ContinueAuthentication;
import com.jrobertgardzinski.security.orchestration.authentication.Authentication;
import com.jrobertgardzinski.security.usecase.mfa.CapturingCodeChannel;
import com.jrobertgardzinski.security.usecase.mfa.CodeFactor;
import com.jrobertgardzinski.security.usecase.mfa.FactorRegistry;
import com.jrobertgardzinski.security.usecase.mfa.FakePendingAuthenticationRepository;
import com.jrobertgardzinski.security.usecase.mfa.MfaChain;
import com.jrobertgardzinski.security.usecase.mfa.OpenMfaChain;
import com.jrobertgardzinski.security.usecase.password.VerifyPassword;
import com.jrobertgardzinski.security.usecase.throttle.SourceThrottle;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The bridge takes strings and answers in plain values; what it decides on its own is what an
 * unreadable credential means, and when a source has asked too often.
 */
class AuthenticationServiceTest {

    private static final String SOURCE = "192.168.0.1";
    private static final String EMAIL = "user@example.com";
    private static final String PASSWORD = "StrongPassword1!";
    private static final int MAX_FAILURES = 3;
    private static final int BLOCK_MINUTES = 5;

    private final AdjustableClock clock = new AdjustableClock(Instant.parse("2026-06-15T10:00:00Z"), ZoneOffset.UTC);
    private final FakeUserRepository users = new FakeUserRepository();
    private final FakeRejectedAuthenticationRepository rejections = new FakeRejectedAuthenticationRepository();
    private final FakeHashAlgorithm hashAlgorithm = new FakeHashAlgorithm();

    private final FakeEnrolledFactorRepository enrolledFactors = new FakeEnrolledFactorRepository();
    private final CapturingCodeChannel mailbox = new CapturingCodeChannel(FactorType.EMAIL_CODE);

    private final AuthenticationService service = service(30);

    private AuthenticationService service(int maxPerWindow) {
        // the deployment offers the e-mail code; whether a sign-in is single-factor is down to
        // what the account has enrolled
        MfaChain mfaChain = new MfaChain(
                new FactorRegistry(List.of(
                        new CodeFactor(mailbox, raw -> "hash:" + raw, ChallengeCodeConfig.withDefaults(), clock))),
                ChallengeCodeConfig.withDefaults(),
                enrolledFactors,
                raw -> "hash:" + raw, clock, 10);
        FakePendingAuthenticationRepository pendingRepository = new FakePendingAuthenticationRepository();
        SignIns useCases = SignIns.assemble(
                users, rejections, new FakeAuthenticationBlockRepository(),
                new FakeSessionRepository(clock),
                new VerifyPassword(users, hashAlgorithm),
                BruteForceConfig.builder()
                        .maxFailures(MAX_FAILURES)
                        .failureWindowMinutes(15)
                        .minBlockMinutes(BLOCK_MINUTES)
                        .maxBlockMinutes(BLOCK_MINUTES)
                        .build(),
                new SessionTokensConfig(new RefreshTokenValidityInHours(24), new AccessTokenValidityInHours(1)),
                clock,
                () -> BLOCK_MINUTES,
                AccessTokenMintPort.RANDOM,
                enrolledFactors,
                mfaChain,
                pendingRepository,
                new OpenMfaChain(mfaChain, pendingRepository),
                new SourceThrottle(maxPerWindow, Duration.ofMinutes(15), clock));
        return new AuthenticationService(
                new OrchestrationRunner(new FakeTransactions()),
                useCases.authentication(),
                useCases.continueAuthentication());
    }

    private void aVerifiedUserWithTheEmailFactor() {
        aVerifiedUser();
        enrolledFactors.enrol(new EnrolledFactor(Email.of(EMAIL), FactorType.EMAIL_CODE, "E-mail code", 0, EMAIL));
    }

    /** The password step of a sign-in that owes a factor: the ticket the factor step is presented against. */
    private String theTicketOf(AuthenticationService service) {
        return assertInstanceOf(
                Authentication.Result.MfaRequired.class,
                service.authenticate(Optional.of(EMAIL), Optional.of(PASSWORD), SOURCE, "")).ticket();
    }

    private void aVerifiedUser() {
        anUnverifiedUser();
        users.markVerified(Email.of(EMAIL));
    }

    private void anUnverifiedUser() {
        users.save(new User(Email.of(EMAIL), hashAlgorithm.hash(PlaintextPassword.of(PASSWORD))));
    }

    @Test
    void the_right_credentials_answer_with_both_tokens_as_strings() {
        aVerifiedUser();

        Authentication.Result outcome = service.authenticate(Optional.of(EMAIL), Optional.of(PASSWORD), SOURCE, "a browser");

        Authentication.Result.Authenticated authenticated =
                assertInstanceOf(Authentication.Result.Authenticated.class, outcome);
        assertFalse(authenticated.session().plainAccessToken().isBlank());
        assertFalse(authenticated.session().plainRefreshToken().isBlank());
    }

    @Test
    void a_wrong_password_is_rejected() {
        aVerifiedUser();

        Authentication.Result outcome = service.authenticate(Optional.of(EMAIL), Optional.of("WrongButStrongPassword1!"), SOURCE, "");

        assertInstanceOf(Authentication.Result.Rejected.class, outcome);
    }

    @Test
    void an_address_the_domain_cannot_construct_is_unreadable_and_costs_no_failure() {
        aVerifiedUser();

        for (int attempt = 0; attempt < MAX_FAILURES + 1; attempt++) {
            assertInstanceOf(
                    Authentication.Result.UnreadableCredentials.class,
                    service.authenticate(Optional.of("not-an-address"), Optional.of(PASSWORD), SOURCE, ""));
        }

        // nothing was charged: the real account still signs in from the same source
        assertInstanceOf(
                Authentication.Result.Authenticated.class,
                service.authenticate(Optional.of(EMAIL), Optional.of(PASSWORD), SOURCE, ""));
    }

    @Test
    void a_missing_address_or_password_is_unreadable_not_an_exception() {
        assertInstanceOf(
                Authentication.Result.UnreadableCredentials.class,
                service.authenticate(Optional.empty(), Optional.of(PASSWORD), SOURCE, ""));
        assertInstanceOf(
                Authentication.Result.UnreadableCredentials.class,
                service.authenticate(Optional.of(EMAIL), Optional.empty(), SOURCE, ""));
    }

    @Test
    void the_right_credentials_of_an_unverified_address_are_not_a_session() {
        anUnverifiedUser();

        Authentication.Result outcome = service.authenticate(Optional.of(EMAIL), Optional.of(PASSWORD), SOURCE, "");

        assertInstanceOf(Authentication.Result.EmailNotVerified.class, outcome);
    }

    @Test
    void the_failure_limit_blocks_and_says_until_when() {
        aVerifiedUser();
        for (int attempt = 0; attempt < MAX_FAILURES; attempt++) {
            service.authenticate(Optional.of(EMAIL), Optional.of("WrongButStrongPassword1!"), SOURCE, "");
        }

        Authentication.Result outcome = service.authenticate(Optional.of(EMAIL), Optional.of(PASSWORD), SOURCE, "");

        Authentication.Result.Blocked blocked =
                assertInstanceOf(Authentication.Result.Blocked.class, outcome);
        assertEquals(LocalDateTime.now(clock).plusMinutes(BLOCK_MINUTES), blocked.authenticationBlock().expiryDate());
    }

    @Test
    void a_source_that_spent_its_window_is_throttled_before_any_credential_is_looked_at() {
        aVerifiedUser();
        AuthenticationService throttled = service(1);
        throttled.authenticate(Optional.of(EMAIL), Optional.of(PASSWORD), SOURCE, "");

        Authentication.Result outcome = throttled.authenticate(Optional.of(EMAIL), Optional.of(PASSWORD), SOURCE, "");

        Authentication.Result.Throttled refusal =
                assertInstanceOf(Authentication.Result.Throttled.class, outcome);
        assertTrue(refusal.retryAfterSeconds() > 0);
    }

    @Test
    void the_right_password_of_an_account_with_a_factor_is_a_ticket_and_the_code_completes_it() {
        aVerifiedUserWithTheEmailFactor();

        Authentication.Result.MfaRequired mfaRequired = assertInstanceOf(
                Authentication.Result.MfaRequired.class,
                service.authenticate(Optional.of(EMAIL), Optional.of(PASSWORD), SOURCE, ""));
        assertEquals("EMAIL_CODE", mfaRequired.nextFactor().value());

        ContinueAuthentication.Result.Completed authenticated = assertInstanceOf(
                ContinueAuthentication.Result.Completed.class,
                service.presentFactor(Optional.of(mfaRequired.ticket()), Optional.of(mailbox.lastCodeFor(EMAIL)), SOURCE));
        assertFalse(authenticated.session().plainAccessToken().isBlank());
        assertFalse(authenticated.session().plainRefreshToken().isBlank());
    }

    @Test
    void a_wrong_code_says_how_many_tries_are_left() {
        aVerifiedUserWithTheEmailFactor();
        String ticket = theTicketOf(service);

        ContinueAuthentication.Result.WrongProof wrongProof = assertInstanceOf(
                ContinueAuthentication.Result.WrongProof.class,
                service.presentFactor(Optional.of(ticket), Optional.of("not-the-code"), SOURCE));

        assertEquals(ChallengeCodeConfig.withDefaults().maxAttempts().value() - 1, wrongProof.attemptsLeft());
    }

    @Test
    void a_ticket_nobody_opened_is_invalid() {
        assertInstanceOf(
                ContinueAuthentication.Result.InvalidTicket.class,
                service.presentFactor(Optional.of("a-ticket-nobody-opened"), Optional.of("000000"), SOURCE));
    }

    @Test
    void a_missing_or_blank_ticket_or_proof_is_said_before_anything_is_judged() {
        aVerifiedUserWithTheEmailFactor();
        String ticket = theTicketOf(service);

        assertInstanceOf(
                ContinueAuthentication.Result.MissingTicketOrProof.class,
                service.presentFactor(Optional.empty(), Optional.of("000000"), SOURCE));
        assertInstanceOf(
                ContinueAuthentication.Result.MissingTicketOrProof.class,
                service.presentFactor(Optional.of(ticket), Optional.of("   "), SOURCE));

        // neither cost the ticket a try: the right code still completes it
        assertInstanceOf(
                ContinueAuthentication.Result.Completed.class,
                service.presentFactor(Optional.of(ticket), Optional.of(mailbox.lastCodeFor(EMAIL)), SOURCE));
    }

    @Test
    void the_factor_step_spends_the_same_window_as_the_password_step() {
        aVerifiedUserWithTheEmailFactor();
        AuthenticationService throttled = service(2);
        String ticket = theTicketOf(throttled);
        throttled.presentFactor(Optional.of(ticket), Optional.of("not-the-code"), SOURCE);

        // two attempts were the whole window, one of each kind: the right code is not even looked at
        ContinueAuthentication.Result.Throttled refusal = assertInstanceOf(
                ContinueAuthentication.Result.Throttled.class,
                throttled.presentFactor(Optional.of(ticket), Optional.of(mailbox.lastCodeFor(EMAIL)), SOURCE));
        assertTrue(refusal.retryAfterSeconds() > 0);
        assertInstanceOf(
                Authentication.Result.Throttled.class,
                throttled.authenticate(Optional.of(EMAIL), Optional.of(PASSWORD), SOURCE, ""));
    }
}
