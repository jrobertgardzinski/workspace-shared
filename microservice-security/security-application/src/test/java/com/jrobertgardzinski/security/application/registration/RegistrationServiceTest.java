package com.jrobertgardzinski.security.application.registration;

import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;
import com.jrobertgardzinski.password.domain.PasswordError;
import com.jrobertgardzinski.clock.AdjustableClock;
import com.jrobertgardzinski.email.config.EmailPolicy;
import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.email.policy.AdmitEmail;
import com.jrobertgardzinski.password.domain.HashedPassword;
import com.jrobertgardzinski.password.policy.CreatePasswordHash;
import com.jrobertgardzinski.password.policy.PasswordPolicy;
import com.jrobertgardzinski.security.application.feature.support.FakeHashAlgorithm;
import com.jrobertgardzinski.security.domain.entity.User;
import com.jrobertgardzinski.security.domain.repository.FakeUserRepository;
import com.jrobertgardzinski.security.orchestration.registration.Register;
import com.jrobertgardzinski.security.usecase.throttle.SourceThrottle;
import com.jrobertgardzinski.security.usecase.verification.StartEmailVerification;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The bridge takes strings and answers in plain values; what it decides on its own is who gets
 * which mail, and when a source has asked too often.
 */
class RegistrationServiceTest {

    private static final String SOURCE = "192.168.0.1";
    private static final String STRONG_PASSWORD = "StrongPassword1!";

    private final AdjustableClock clock = new AdjustableClock(Instant.parse("2026-06-15T10:00:00Z"), ZoneOffset.UTC);
    private final FakeUserRepository users = new FakeUserRepository(clock);
    private final List<String> verificationLinks = new ArrayList<>();
    private final List<String> alreadyRegisteredNotices = new ArrayList<>();

    private final RegistrationService service = service(5);

    private RegistrationService service(int maxPerWindow) {
        return new RegistrationService(
                new OrchestrationRunner(new FakeTransactions()),
                new Register(
                        users,
                        new AdmitEmail(new EmailPolicy()),
                        new CreatePasswordHash(new FakeHashAlgorithm(), PasswordPolicy::withDefaults),
                        new StartEmailVerification(
                                users,
                                (email, token) -> verificationLinks.add(email.value())),
                        email -> alreadyRegisteredNotices.add(email.value()),
                        new SourceThrottle(maxPerWindow, Duration.ofMinutes(15), clock)));
    }

    @Test
    void a_fresh_address_is_registered_and_mailed_a_verification_link() {
        Register.Result outcome = service.register(Optional.of("user@example.com"), Optional.of(STRONG_PASSWORD), SOURCE);

        assertInstanceOf(Register.Result.Registered.class, outcome);
        assertTrue(users.findBy(Email.of("user@example.com")).isPresent());
        assertEquals(List.of("user@example.com"), verificationLinks);
        assertTrue(alreadyRegisteredNotices.isEmpty());
    }

    @Test
    void a_taken_and_verified_address_gets_the_notice_and_no_link() {
        Email taken = Email.of("user@example.com");
        users.save(new User(taken, new HashedPassword("seed-hash")));
        users.markVerified(taken);

        Register.Result outcome = service.register(Optional.of("user@example.com"), Optional.of(STRONG_PASSWORD), SOURCE);

        assertInstanceOf(Register.Result.EmailAlreadyTaken.class, outcome);
        assertEquals(List.of("user@example.com"), alreadyRegisteredNotices);
        assertTrue(verificationLinks.isEmpty());
    }

    @Test
    void a_taken_but_unverified_address_gets_a_fresh_link_and_no_notice() {
        users.save(new User(Email.of("user@example.com"), new HashedPassword("seed-hash")));

        Register.Result outcome = service.register(Optional.of("user@example.com"), Optional.of(STRONG_PASSWORD), SOURCE);

        assertInstanceOf(Register.Result.EmailAlreadyTaken.class, outcome);
        assertEquals(List.of("user@example.com"), verificationLinks);
        assertTrue(alreadyRegisteredNotices.isEmpty());
    }

    @Test
    void strings_the_domain_cannot_construct_come_back_as_broken_rules_of_both_channels() {
        Register.Result outcome = service.register(Optional.of("not-an-address"), Optional.of("weak"), SOURCE);

        Register.Result.BothRejected rejected =
                assertInstanceOf(Register.Result.BothRejected.class, outcome);
        assertFalse(rejected.emailErrors().isEmpty());
        assertTrue(
                rejected.passwordErrors().contains(PasswordError.MIN_LENGTH_NOT_MET),
                "the broken rule is named: " + rejected.passwordErrors());
        assertEquals(
                PasswordPolicy.withDefaults().minLength(), rejected.policy().minLength(),
                "and it comes with the policy in force");
        assertTrue(verificationLinks.isEmpty());
    }

    @Test
    void a_missing_address_and_password_are_broken_rules_not_exceptions() {
        Register.Result outcome = service.register(Optional.empty(), Optional.empty(), SOURCE);

        Register.Result.BothRejected rejected =
                assertInstanceOf(Register.Result.BothRejected.class, outcome);
        assertFalse(rejected.emailErrors().isEmpty());
        assertFalse(rejected.passwordErrors().isEmpty());
    }

    @Test
    void a_channel_that_passed_is_not_in_the_refusal() {
        Register.Result outcome = service.register(Optional.of("user@example.com"), Optional.of("weak"), SOURCE);

        Register.Result.PasswordRejected rejected =
                assertInstanceOf(Register.Result.PasswordRejected.class, outcome);
        assertFalse(rejected.passwordErrors().isEmpty());
    }

    @Test
    void a_source_that_spent_its_window_is_throttled_before_anything_is_judged() {
        RegistrationService throttled = service(1);
        throttled.register(Optional.of("first@example.com"), Optional.of(STRONG_PASSWORD), SOURCE);

        Register.Result outcome = throttled.register(Optional.of("second@example.com"), Optional.of(STRONG_PASSWORD), SOURCE);

        Register.Result.Throttled refusal =
                assertInstanceOf(Register.Result.Throttled.class, outcome);
        assertTrue(refusal.retryAfterSeconds() > 0);
        assertTrue(users.findBy(Email.of("second@example.com")).isEmpty());
    }

    @Test
    void another_source_has_a_window_of_its_own() {
        RegistrationService throttled = service(1);
        throttled.register(Optional.of("first@example.com"), Optional.of(STRONG_PASSWORD), SOURCE);

        Register.Result outcome = throttled.register(Optional.of("second@example.com"), Optional.of(STRONG_PASSWORD), "192.168.0.2");

        assertInstanceOf(Register.Result.Registered.class, outcome);
    }
}
