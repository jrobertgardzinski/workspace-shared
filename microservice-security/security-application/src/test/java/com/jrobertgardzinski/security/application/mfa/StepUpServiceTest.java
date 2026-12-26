package com.jrobertgardzinski.security.application.mfa;

import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;
import com.jrobertgardzinski.clock.AdjustableClock;
import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.password.domain.PlaintextPassword;
import com.jrobertgardzinski.security.application.OneShotElevations;
import com.jrobertgardzinski.security.application.feature.support.FakeHashAlgorithm;
import com.jrobertgardzinski.security.config.mfa.ChallengeCodeConfig;
import com.jrobertgardzinski.security.config.mfa.StepUpPolicy;
import com.jrobertgardzinski.security.domain.entity.EnrolledFactor;
import com.jrobertgardzinski.security.domain.entity.User;
import com.jrobertgardzinski.security.domain.repository.FakeEnrolledFactorRepository;
import com.jrobertgardzinski.security.domain.repository.FakeUserRepository;
import com.jrobertgardzinski.security.domain.vo.FactorType;
import com.jrobertgardzinski.security.domain.vo.StepUpAction;
import com.jrobertgardzinski.security.usecase.mfa.CapturingCodeChannel;
import com.jrobertgardzinski.security.usecase.mfa.CodeFactor;
import com.jrobertgardzinski.security.orchestration.mfa.ContinueStepUp;
import com.jrobertgardzinski.security.usecase.mfa.FactorRegistry;
import com.jrobertgardzinski.security.usecase.mfa.MfaChain;
import com.jrobertgardzinski.security.usecase.mfa.PresentProof;
import com.jrobertgardzinski.security.orchestration.mfa.StepUp;
import com.jrobertgardzinski.security.usecase.mfa.StepUpRepository;
import com.jrobertgardzinski.security.usecase.password.VerifyPassword;
import com.jrobertgardzinski.security.usecase.throttle.SourceThrottle;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The bridge takes strings and answers in plain values; what it decides on its own is whose window
 * an attempt is counted in, and that somebody who has just proved themselves owes it nothing.
 */
class StepUpServiceTest {

    private static final String OWNER = "owner@example.com";
    private static final String PASSWORD = "StrongPassword1!";
    private static final String ACCESS_TOKEN = "the-access-token";

    private final AdjustableClock clock = new AdjustableClock(Instant.parse("2026-06-15T10:00:00Z"), ZoneOffset.UTC);
    private final FakeUserRepository users = new FakeUserRepository(clock);
    private final FakeEnrolledFactorRepository enrolledFactors = new FakeEnrolledFactorRepository();
    private final FakeHashAlgorithm hashAlgorithm = new FakeHashAlgorithm();
    private final CapturingCodeChannel mailbox = new CapturingCodeChannel(FactorType.EMAIL_CODE);
    private final OneShotElevations elevations = new OneShotElevations();
    private final Tickets tickets = new Tickets();

    private final StepUpService service = service(30);

    /** Step-ups in flight, without the deadline the real store keeps. */
    private static final class Tickets implements StepUpRepository {

        private final Map<String, StepUpPending> byTicket = new HashMap<>();

        @Override
        public String open(StepUpPending pending) {
            String ticket = UUID.randomUUID().toString();
            byTicket.put(ticket, pending);
            return ticket;
        }

        @Override
        public Optional<StepUpPending> find(String ticket) {
            return Optional.ofNullable(byTicket.get(ticket));
        }

        @Override
        public void replace(String ticket, StepUpPending pending) {
            byTicket.put(ticket, pending);
        }

        @Override
        public void close(String ticket) {
            byTicket.remove(ticket);
        }
    }

    private StepUpService service(int maxPerWindow) {
        MfaChain mfaChain = new MfaChain(
                new FactorRegistry(List.of(
                        new CodeFactor(mailbox, raw -> "hash:" + raw, ChallengeCodeConfig.withDefaults(), clock))),
                ChallengeCodeConfig.withDefaults(),
                enrolledFactors,
                raw -> "hash:" + raw, clock, 10);
        SourceThrottle window = new SourceThrottle(maxPerWindow, Duration.ofMinutes(15), clock);
        return new StepUpService(
                new OrchestrationRunner(new FakeTransactions()),
                new StepUp(
                        StepUpPolicy.withDefaults(),
                        new VerifyPassword(users, hashAlgorithm),
                        users, enrolledFactors, mfaChain, tickets, elevations, window),
                new ContinueStepUp(
                        new PresentProof(mfaChain, tickets.chains(), clock),
                        tickets, elevations, window));
    }

    private void anAccountOf(String email) {
        users.save(new User(Email.of(email), hashAlgorithm.hash(PlaintextPassword.of(PASSWORD))));
    }

    private void theOwnerHasTheEmailFactor() {
        enrolledFactors.enrol(new EnrolledFactor(Email.of(OWNER), FactorType.EMAIL_CODE, "E-mail code", 0, OWNER));
    }

    @Test
    void the_right_password_elevates_the_token_for_the_action_named() {
        anAccountOf(OWNER);

        assertInstanceOf(
                StepUp.Result.Elevated.class,
                service.start(OWNER, Optional.of(ACCESS_TOKEN), Optional.of("delete-account"), Optional.of(PASSWORD)));

        assertTrue(elevations.holds(ACCESS_TOKEN, StepUpAction.DELETE_ACCOUNT));
        assertFalse(elevations.holds(ACCESS_TOKEN, StepUpAction.CHANGE_EMAIL));
    }

    @Test
    void a_wrong_a_missing_and_a_blank_password_are_one_answer() {
        anAccountOf(OWNER);

        for (String password : new String[] {"WrongButStrongPassword1!", null, "   "}) {
            assertInstanceOf(
                    StepUp.Result.WrongPassword.class,
                    service.start(OWNER, Optional.of(ACCESS_TOKEN), Optional.of("delete-account"), Optional.ofNullable(password)));
        }

        assertFalse(elevations.holds(ACCESS_TOKEN, StepUpAction.DELETE_ACCOUNT));
    }

    @Test
    void an_action_outside_the_catalogue_mints_nothing() {
        anAccountOf(OWNER);

        assertInstanceOf(
                StepUp.Result.UnknownAction.class,
                service.start(OWNER, Optional.of(ACCESS_TOKEN), Optional.of("make-me-admin"), Optional.of(PASSWORD)));
        assertInstanceOf(
                StepUp.Result.UnknownAction.class,
                service.start(OWNER, Optional.of(ACCESS_TOKEN), Optional.empty(), Optional.of(PASSWORD)));
    }

    @Test
    void an_account_gone_from_under_a_live_token_is_not_a_wrong_password() {
        assertInstanceOf(
                StepUp.Result.AccountGone.class,
                service.start("gone@example.com", Optional.of(ACCESS_TOKEN), Optional.of("delete-account"), Optional.of(PASSWORD)));
    }

    @Test
    void an_account_with_nothing_to_prove_with_is_told_so() {
        anAccountOf(OWNER);
        users.setPasswordless(Email.of(OWNER), true);

        assertInstanceOf(
                StepUp.Result.NothingToProveWith.class,
                service.start(OWNER, Optional.of(ACCESS_TOKEN), Optional.of("delete-account"), Optional.empty()));
    }

    @Test
    void an_enrolled_factor_is_walked_after_the_password_and_only_then_elevates() {
        anAccountOf(OWNER);
        theOwnerHasTheEmailFactor();

        StepUp.Result.FactorRequired factorRequired = assertInstanceOf(
                StepUp.Result.FactorRequired.class,
                service.start(OWNER, Optional.of(ACCESS_TOKEN), Optional.of("delete-account"), Optional.of(PASSWORD)));
        assertEquals("EMAIL_CODE", factorRequired.nextFactor().value());
        assertFalse(elevations.holds(ACCESS_TOKEN, StepUpAction.DELETE_ACCOUNT));

        ContinueStepUp.Result.WrongProof wrongProof = assertInstanceOf(
                ContinueStepUp.Result.WrongProof.class,
                service.presentFactor(OWNER, Optional.of(factorRequired.ticket()), Optional.of("not-the-code")));
        assertEquals(ChallengeCodeConfig.withDefaults().maxAttempts().value() - 1, wrongProof.attemptsLeft());

        assertInstanceOf(
                ContinueStepUp.Result.Elevated.class,
                service.presentFactor(OWNER, Optional.of(factorRequired.ticket()), Optional.of(mailbox.lastCodeFor(OWNER))));
        assertTrue(elevations.holds(ACCESS_TOKEN, StepUpAction.DELETE_ACCOUNT));
    }

    @Test
    void a_missing_ticket_or_proof_and_a_ticket_nobody_opened_are_told_apart() {
        anAccountOf(OWNER);

        assertInstanceOf(
                ContinueStepUp.Result.MissingTicketOrProof.class,
                service.presentFactor(OWNER, Optional.empty(), Optional.of("000000")));
        assertInstanceOf(
                ContinueStepUp.Result.MissingTicketOrProof.class,
                service.presentFactor(OWNER, Optional.of("a-ticket"), Optional.of("  ")));
        assertInstanceOf(
                ContinueStepUp.Result.InvalidTicket.class,
                service.presentFactor(OWNER, Optional.of("a-ticket-nobody-opened"), Optional.of("000000")));
    }

    @Test
    void the_window_is_the_callers_own_and_both_steps_spend_it() {
        anAccountOf(OWNER);
        anAccountOf("colleague@example.com");
        StepUpService throttled = service(1);

        throttled.start(OWNER, Optional.of(ACCESS_TOKEN), Optional.of("delete-account"), Optional.of("WrongButStrongPassword1!"));

        // the right password is not even looked at, on either step
        StepUp.Result.Throttled refusal = assertInstanceOf(
                StepUp.Result.Throttled.class,
                throttled.start(OWNER, Optional.of(ACCESS_TOKEN), Optional.of("delete-account"), Optional.of(PASSWORD)));
        assertTrue(refusal.retryAfterSeconds() > 0);
        assertInstanceOf(
                ContinueStepUp.Result.Throttled.class,
                throttled.presentFactor(OWNER, Optional.of("a-ticket"), Optional.of("000000")));

        // somebody else's spent window does not answer for this caller
        assertInstanceOf(
                StepUp.Result.Elevated.class,
                throttled.start("colleague@example.com", Optional.of("another-token"), Optional.of("delete-account"), Optional.of(PASSWORD)));
    }

    @Test
    void proving_yourself_forgives_the_window() {
        anAccountOf(OWNER);
        StepUpService twoPerWindow = service(2);

        twoPerWindow.start(OWNER, Optional.of(ACCESS_TOKEN), Optional.of("delete-account"), Optional.of("WrongButStrongPassword1!"));
        assertInstanceOf(
                StepUp.Result.Elevated.class,
                twoPerWindow.start(OWNER, Optional.of(ACCESS_TOKEN), Optional.of("delete-account"), Optional.of(PASSWORD)));

        // a third attempt in the same window: charged, it would be refused before it is judged
        assertInstanceOf(
                StepUp.Result.WrongPassword.class,
                twoPerWindow.start(OWNER, Optional.of(ACCESS_TOKEN), Optional.of("delete-account"), Optional.of("WrongButStrongPassword1!")));
    }
}
