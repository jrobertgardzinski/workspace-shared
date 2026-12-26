package com.jrobertgardzinski.security.application.account;

import com.jrobertgardzinski.clock.AdjustableClock;
import com.jrobertgardzinski.email.config.EmailPolicy;
import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;
import com.jrobertgardzinski.email.policy.AdmitEmail;
import com.jrobertgardzinski.password.domain.PlaintextPassword;
import com.jrobertgardzinski.password.policy.CreatePasswordHash;
import com.jrobertgardzinski.password.policy.PasswordPolicy;
import com.jrobertgardzinski.security.application.OneShotElevations;
import com.jrobertgardzinski.security.application.feature.support.FakeHashAlgorithm;
import com.jrobertgardzinski.security.domain.entity.User;
import com.jrobertgardzinski.security.domain.repository.FakeEnrolledFactorRepository;
import com.jrobertgardzinski.security.domain.repository.FakeMailedLinkRepository;
import com.jrobertgardzinski.security.domain.repository.FakeSessionRepository;
import com.jrobertgardzinski.security.domain.repository.FakeUserRepository;
import com.jrobertgardzinski.security.domain.vo.StepUpAction;
import com.jrobertgardzinski.security.orchestration.account.ChangePassword;
import com.jrobertgardzinski.security.orchestration.account.ConfirmEmailChange;
import com.jrobertgardzinski.security.orchestration.account.RequestEmailChange;
import com.jrobertgardzinski.security.usecase.password.VerifyPassword;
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
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The bridge takes strings and answers in plain values; what it decides on its own is the order of
 * the gates in front of a change, and who is told by mail when an address is taken.
 */
class AccountServiceTest {

    private static final String SOURCE = "192.168.0.1";
    private static final String OWNER = "owner@example.com";
    private static final String PASSWORD = "StrongPassword1!";
    private static final String ACCESS_TOKEN = "the-access-token";

    private final AdjustableClock clock = new AdjustableClock(Instant.parse("2026-06-15T10:00:00Z"), ZoneOffset.UTC);
    private final FakeUserRepository users = new FakeUserRepository(clock);
    private final FakeMailedLinkRepository links = new FakeMailedLinkRepository(clock);
    private final FakeHashAlgorithm hashAlgorithm = new FakeHashAlgorithm();
    private final List<String> changeLinks = new ArrayList<>();
    private final List<String> alreadyRegisteredNotices = new ArrayList<>();
    private final OneShotElevations elevations = new OneShotElevations();

    private final AccountService service = service(10);

    private AccountService service(int maxPerWindow) {
        FakeSessionRepository sessions = new FakeSessionRepository(clock);
        CreatePasswordHash createPasswordHash = new CreatePasswordHash(hashAlgorithm, PasswordPolicy::withDefaults);
        return new AccountService(
                new OrchestrationRunner(new FakeTransactions()),
                new ChangePassword(
                        users, new VerifyPassword(users, hashAlgorithm), createPasswordHash, sessions,
                        new SourceThrottle(maxPerWindow, Duration.ofMinutes(15), clock)),
                new RequestEmailChange(
                        users,
                        links,
                        (email, token) -> changeLinks.add(email.value()),
                        new AdmitEmail(new EmailPolicy()),
                        elevations,
                        email -> alreadyRegisteredNotices.add(email.value())),
                new ConfirmEmailChange(
                        links, users, new FakeEnrolledFactorRepository(), sessions,
                        Duration.ofMinutes(1440), clock));
    }

    private void theOwnerExists() {
        users.save(new User(Email.of(OWNER), hashAlgorithm.hash(PlaintextPassword.of(PASSWORD))));
    }

    @Test
    void the_right_current_password_changes_it() {
        theOwnerExists();

        ChangePassword.Result result =
                service.changePassword(OWNER, Optional.of(PASSWORD), Optional.of("AnotherStrongPassword2!"), SOURCE);

        assertInstanceOf(ChangePassword.Result.Changed.class, result);
    }

    @Test
    void a_wrong_current_password_is_not_an_account_that_is_gone() {
        theOwnerExists();

        assertInstanceOf(
                ChangePassword.Result.WrongPassword.class,
                service.changePassword(OWNER, Optional.of("WrongButStrongPassword1!"), Optional.of("AnotherStrongPassword2!"), SOURCE));
        assertInstanceOf(
                ChangePassword.Result.AccountGone.class,
                service.changePassword("gone@example.com", Optional.of(PASSWORD), Optional.of("AnotherStrongPassword2!"), SOURCE));
    }

    @Test
    void a_missing_or_blank_password_is_the_edges_to_refuse_and_proves_or_sets_nothing_if_it_gets_here() {
        theOwnerExists();

        // the controller answers a request with no password in it before it asks anything of the
        // account; should one arrive all the same, a missing current password is not the right
        // one, and a blank new password is a broken rule
        assertInstanceOf(
                ChangePassword.Result.WrongPassword.class,
                service.changePassword(OWNER, Optional.empty(), Optional.of("AnotherStrongPassword2!"), SOURCE));
        assertInstanceOf(
                ChangePassword.Result.Rejected.class,
                service.changePassword(OWNER, Optional.of(PASSWORD), Optional.of("   "), SOURCE));
    }

    @Test
    void a_weak_new_password_comes_back_as_broken_rules() {
        theOwnerExists();

        ChangePassword.Result.Rejected rejected = assertInstanceOf(
                ChangePassword.Result.Rejected.class,
                service.changePassword(OWNER, Optional.of(PASSWORD), Optional.of("weak"), SOURCE));

        assertFalse(rejected.passwordErrors().isEmpty());
    }

    @Test
    void a_source_that_spent_its_window_is_throttled_even_with_a_missing_password() {
        theOwnerExists();
        AccountService throttled = service(1);
        throttled.changePassword(OWNER, Optional.of(PASSWORD), Optional.of("AnotherStrongPassword2!"), SOURCE);

        // the window is counted first: an attempt with nothing in it would still find it spent
        assertInstanceOf(
                ChangePassword.Result.Throttled.class,
                throttled.changePassword(OWNER, Optional.empty(), Optional.empty(), SOURCE));
    }

    @Test
    void a_change_of_address_needs_a_fresh_elevation_and_spends_it() {
        theOwnerExists();

        RequestEmailChange.Result.StepUpRequired refused = assertInstanceOf(
                RequestEmailChange.Result.StepUpRequired.class,
                service.requestEmailChange(OWNER, Optional.of(ACCESS_TOKEN), Optional.of("new@example.com")));
        assertEquals(StepUpAction.CHANGE_EMAIL, refused.action());

        elevations.elevate(ACCESS_TOKEN, StepUpAction.CHANGE_EMAIL);
        assertInstanceOf(
                RequestEmailChange.Result.Requested.class,
                service.requestEmailChange(OWNER, Optional.of(ACCESS_TOKEN), Optional.of("new@example.com")));
        assertEquals(List.of("new@example.com"), changeLinks);

        // one-shot: the same token does not open the door twice
        assertInstanceOf(
                RequestEmailChange.Result.StepUpRequired.class,
                service.requestEmailChange(OWNER, Optional.of(ACCESS_TOKEN), Optional.of("other@example.com")));
    }

    @Test
    void a_request_without_a_bearer_token_has_not_stepped_up() {
        theOwnerExists();

        assertInstanceOf(
                RequestEmailChange.Result.StepUpRequired.class,
                service.requestEmailChange(OWNER, Optional.empty(), Optional.of("new@example.com")));
    }

    @Test
    void a_typo_in_the_new_address_does_not_cost_the_elevation() {
        theOwnerExists();
        elevations.elevate(ACCESS_TOKEN, StepUpAction.CHANGE_EMAIL);

        assertInstanceOf(
                RequestEmailChange.Result.InvalidEmail.class,
                service.requestEmailChange(OWNER, Optional.of(ACCESS_TOKEN), Optional.of("not-an-address")));

        // the elevation is still there for the corrected attempt
        assertInstanceOf(
                RequestEmailChange.Result.Requested.class,
                service.requestEmailChange(OWNER, Optional.of(ACCESS_TOKEN), Optional.of("new@example.com")));
    }

    @Test
    void a_taken_address_is_named_in_the_outcome_and_its_owner_is_told_by_mail() {
        theOwnerExists();
        users.save(new User(Email.of("taken@example.com"), hashAlgorithm.hash(PlaintextPassword.of(PASSWORD))));
        elevations.elevate(ACCESS_TOKEN, StepUpAction.CHANGE_EMAIL);

        assertInstanceOf(
                RequestEmailChange.Result.EmailTaken.class,
                service.requestEmailChange(OWNER, Optional.of(ACCESS_TOKEN), Optional.of("taken@example.com")));

        assertEquals(List.of("taken@example.com"), alreadyRegisteredNotices);
        assertTrue(changeLinks.isEmpty());
    }

    @Test
    void a_token_that_cannot_be_constructed_is_unreadable_not_an_exception() {
        assertInstanceOf(
                ConfirmEmailChange.Result.UnreadableToken.class,
                service.confirmEmailChange(Optional.empty()));
        assertInstanceOf(
                ConfirmEmailChange.Result.TokenNotFound.class,
                service.confirmEmailChange(Optional.of("nobody-was-sent-this")));
    }
}
