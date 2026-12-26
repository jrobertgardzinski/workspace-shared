package com.jrobertgardzinski.security.application.passwordreset;

import com.jrobertgardzinski.clock.AdjustableClock;
import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;
import com.jrobertgardzinski.password.domain.PlaintextPassword;
import com.jrobertgardzinski.password.policy.CreatePasswordHash;
import com.jrobertgardzinski.password.policy.PasswordPolicy;
import com.jrobertgardzinski.security.application.feature.support.FakeHashAlgorithm;
import com.jrobertgardzinski.security.domain.entity.User;
import com.jrobertgardzinski.security.domain.repository.FakeMailedLinkRepository;
import com.jrobertgardzinski.security.domain.repository.FakeSessionRepository;
import com.jrobertgardzinski.security.domain.repository.FakeUserRepository;
import com.jrobertgardzinski.security.orchestration.passwordreset.RequestPasswordReset;
import com.jrobertgardzinski.security.orchestration.passwordreset.ResetPassword;
import com.jrobertgardzinski.security.usecase.throttle.SourceThrottle;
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

/**
 * The bridge takes strings, builds from them what each use case asks for, and hands back what the
 * use case decided, untouched. What is checked here is that the right string reaches the right
 * place; what each decision IS belongs to the use cases' own tests.
 */
class PasswordResetServiceTest {

    private static final String SOURCE = "192.168.0.1";
    private static final String OWNER = "owner@example.com";

    private final AdjustableClock clock = new AdjustableClock(Instant.parse("2026-06-15T10:00:00Z"), ZoneOffset.UTC);
    private final FakeUserRepository users = new FakeUserRepository(clock);
    private final FakeMailedLinkRepository links = new FakeMailedLinkRepository(clock);
    private final FakeHashAlgorithm hashAlgorithm = new FakeHashAlgorithm();
    /** The raw tokens that were "mailed", in order. */
    private final List<String> mailedTokens = new ArrayList<>();

    private final PasswordResetService service = service(5);

    private PasswordResetService service(int maxPerWindow) {
        return new PasswordResetService(
                new OrchestrationRunner(new FakeTransactions()),
                new RequestPasswordReset(
                        links, users,
                        (email, token) -> mailedTokens.add(token.value()),
                        new SourceThrottle(maxPerWindow, Duration.ofMinutes(15), clock)),
                new ResetPassword(
                        links, users,
                        new CreatePasswordHash(hashAlgorithm, PasswordPolicy::withDefaults),
                        new FakeSessionRepository(clock),
                        Duration.ofMinutes(60), clock));
    }

    private void theOwnerExists() {
        users.save(new User(Email.of(OWNER), hashAlgorithm.hash(PlaintextPassword.of("StrongPassword1!"))));
    }

    @Test
    void the_strings_become_an_address_the_use_case_can_tell_apart() {
        theOwnerExists();

        assertInstanceOf(RequestPasswordReset.Result.LinkSent.class, service.requestLink(Optional.of(OWNER), SOURCE));
        assertInstanceOf(
                RequestPasswordReset.Result.UserNotFound.class,
                service.requestLink(Optional.of("stranger@example.com"), SOURCE));
        assertInstanceOf(
                RequestPasswordReset.Result.UnreadableEmail.class,
                service.requestLink(Optional.of("not-an-address"), SOURCE));
        assertInstanceOf(
                RequestPasswordReset.Result.UnreadableEmail.class,
                service.requestLink(Optional.empty(), SOURCE));

        assertEquals(1, mailedTokens.size(), "only the known address was mailed");
    }

    @Test
    void a_source_that_is_not_an_address_is_a_refusal_not_an_exception() {
        theOwnerExists();

        assertInstanceOf(
                RequestPasswordReset.Result.UnreadableIpAddress.class,
                service.requestLink(Optional.of(OWNER), "not-an-address"));

        assertEquals(0, mailedTokens.size());
    }

    @Test
    void the_source_string_is_the_one_the_window_counts() {
        theOwnerExists();
        PasswordResetService throttled = service(1);
        throttled.requestLink(Optional.of(OWNER), SOURCE);

        assertInstanceOf(
                RequestPasswordReset.Result.Throttled.class,
                throttled.requestLink(Optional.of(OWNER), SOURCE));
        assertInstanceOf(
                RequestPasswordReset.Result.LinkSent.class,
                throttled.requestLink(Optional.of(OWNER), "192.168.0.2"),
                "another source has a window of its own");
    }

    @Test
    void the_mailed_token_sets_a_new_password_once() {
        theOwnerExists();
        service.requestLink(Optional.of(OWNER), SOURCE);
        String token = mailedTokens.get(0);

        ResetPassword.Result.PasswordReset reset = assertInstanceOf(
                ResetPassword.Result.PasswordReset.class,
                service.reset(Optional.ofNullable(token), Optional.of("AnotherStrongPassword2!")));
        assertEquals(OWNER, reset.email().value());

        assertInstanceOf(
                ResetPassword.Result.TokenNotFound.class,
                service.reset(Optional.ofNullable(token), Optional.of("YetAnotherStrongPassword3!")));
    }

    @Test
    void a_weak_password_comes_back_as_broken_rules() {
        theOwnerExists();
        service.requestLink(Optional.of(OWNER), SOURCE);

        ResetPassword.Result.Rejected rejected = assertInstanceOf(
                ResetPassword.Result.Rejected.class,
                service.reset(Optional.of(mailedTokens.get(0)), Optional.of("weak")));

        assertFalse(rejected.passwordErrors().isEmpty());
    }

    @Test
    void a_token_that_cannot_be_constructed_is_unreadable_not_an_exception() {
        assertInstanceOf(
                ResetPassword.Result.UnreadableToken.class,
                service.reset(Optional.empty(), Optional.of("AnotherStrongPassword2!")));
        assertInstanceOf(
                ResetPassword.Result.UnreadableToken.class,
                service.reset(Optional.of("  "), Optional.of("AnotherStrongPassword2!")));
    }
}
