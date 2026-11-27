package com.jrobertgardzinski.security.orchestration.passwordreset;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.password.domain.HashAlgorithmPort;
import com.jrobertgardzinski.password.domain.HashedPassword;
import com.jrobertgardzinski.password.domain.PasswordError;
import com.jrobertgardzinski.password.domain.PlaintextPassword;
import com.jrobertgardzinski.password.policy.CreatePasswordHash;
import com.jrobertgardzinski.password.policy.PasswordPolicy;
import com.jrobertgardzinski.security.domain.repository.SessionRepository;
import com.jrobertgardzinski.security.domain.repository.MailedLinkRepository;
import com.jrobertgardzinski.security.domain.repository.UserRepository;
import com.jrobertgardzinski.security.domain.vo.token.PasswordResetToken;
import io.qameta.allure.Epic;
import io.qameta.allure.Feature;
import net.jqwik.api.Example;
import net.jqwik.api.Label;
import net.jqwik.api.lifecycle.BeforeTry;
import org.mockito.Mockito;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

@Epic("Use case")
@Feature("Reset password")
class ResetPasswordTest {

    private static final PasswordResetToken TOKEN = new PasswordResetToken("reset-token");
    private static final Email EMAIL = Email.of("user@example.com");
    private static final Supplier<PlaintextPassword> STRONG = () -> PlaintextPassword.of("NewPassword1!");
    private static final Supplier<PlaintextPassword> WEAK = () -> PlaintextPassword.of("weak");
    private static final Supplier<PlaintextPassword> BLANK = () -> PlaintextPassword.of("   ");
    private static final PasswordPolicy POLICY = PasswordPolicy.withDefaults();

    private static final HashAlgorithmPort FAKE_ALGORITHM = new HashAlgorithmPort() {
        @Override
        public HashedPassword hash(PlaintextPassword plaintextPassword) {
            return new HashedPassword("hash:" + plaintextPassword.value());
        }

        @Override
        public boolean verify(HashedPassword hashedPassword, PlaintextPassword plaintextPassword) {
            return hashedPassword.value().equals("hash:" + plaintextPassword.value());
        }
    };

    private static final Duration TTL = Duration.ofMinutes(60);
    /** A steerable clock: "now" is fixed so the age of a reset is a fact of the test, not of the wall. */
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-07-30T12:00:00Z"), ZoneOffset.UTC);
    private static final LocalDateTime NOW = LocalDateTime.now(CLOCK);

    private MailedLinkRepository mailedLinkRepository;
    private UserRepository userRepository;
    private SessionRepository sessions;
    private ResetPassword resetPassword;

    @BeforeTry
    void init() {
        mailedLinkRepository = Mockito.mock(MailedLinkRepository.class);
        userRepository = Mockito.mock(UserRepository.class);
        // the account these examples are about EXISTS; the use case asks, because a link can be
        // clicked after the account it was issued for is gone
        Mockito.when(userRepository.findBy(EMAIL)).thenReturn(Optional.of(
                new com.jrobertgardzinski.security.domain.entity.User(EMAIL, new HashedPassword("hash:old"))));
        sessions = Mockito.mock(SessionRepository.class);
        resetPassword = new ResetPassword(mailedLinkRepository, userRepository,
                new CreatePasswordHash(FAKE_ALGORITHM, () -> POLICY),
                sessions, TTL, CLOCK);
    }

    @Example
    @Label("A valid token and strong password reset the password")
    void valid_token_resets_the_password() {
        Mockito.when(mailedLinkRepository.consumeReset(TOKEN)).thenReturn(
                Optional.of(new MailedLinkRepository.PendingReset(EMAIL, NOW.minusMinutes(5))));

        ResetPassword.Result result = resetPassword.execute(new ResetPassword.Input(() -> TOKEN, STRONG));

        assertEquals(new ResetPassword.Result.PasswordReset(EMAIL), result);
        Mockito.verify(userRepository).updatePassword(EMAIL, new HashedPassword("hash:NewPassword1!"));
    }

    @Example
    @Label("A completed reset revokes every session the old password left behind")
    void a_reset_revokes_every_existing_session() {
        // A reset is what a user reaches for when they believe someone else is on their account.
        // Sessions are rows unrelated to the password hash, so replacing the hash alone left a
        // stolen access token authorizing — and rotating itself on /refresh — for the whole refresh
        // window after the victim did exactly what every guide tells them to do.
        Mockito.when(mailedLinkRepository.consumeReset(TOKEN)).thenReturn(
                Optional.of(new MailedLinkRepository.PendingReset(EMAIL, NOW.minusMinutes(5))));

        assertInstanceOf(ResetPassword.Result.PasswordReset.class, resetPassword.execute(new ResetPassword.Input(() -> TOKEN, STRONG)));

        Mockito.verify(sessions).revokeAllSessions(EMAIL);
    }

    @Example
    @Label("A link redeemed after the account is gone changes nothing and says so")
    void a_link_for_an_account_that_no_longer_exists_is_refused() {
        // The account was deleted (or moved to another address) between the mail and the click.
        // updatePassword matches no row, and this used to answer "your password has been reset".
        Mockito.when(userRepository.findBy(EMAIL)).thenReturn(Optional.empty());
        Mockito.when(mailedLinkRepository.consumeReset(TOKEN)).thenReturn(
                Optional.of(new MailedLinkRepository.PendingReset(EMAIL, NOW.minusMinutes(5))));

        assertInstanceOf(ResetPassword.Result.UserNotFound.class, resetPassword.execute(new ResetPassword.Input(() -> TOKEN, STRONG)));

        Mockito.verify(userRepository, Mockito.never()).updatePassword(Mockito.any(), Mockito.any());
        Mockito.verify(sessions, Mockito.never()).revokeAllSessions(Mockito.any());
    }

    @Example
    @Label("A refused reset leaves the sessions alone")
    void a_refused_reset_revokes_nothing() {
        Mockito.when(mailedLinkRepository.consumeReset(TOKEN)).thenReturn(Optional.empty());

        assertInstanceOf(ResetPassword.Result.TokenNotFound.class, resetPassword.execute(new ResetPassword.Input(() -> TOKEN, STRONG)));

        Mockito.verify(sessions, Mockito.never()).revokeAllSessions(Mockito.any());
    }

    @Example
    @Label("An unknown token is rejected and no password is changed")
    void unknown_token_is_rejected() {
        Mockito.when(mailedLinkRepository.consumeReset(TOKEN)).thenReturn(Optional.empty());

        assertInstanceOf(ResetPassword.Result.TokenNotFound.class, resetPassword.execute(new ResetPassword.Input(() -> TOKEN, STRONG)));

        Mockito.verify(userRepository, Mockito.never()).updatePassword(Mockito.any(), Mockito.any());
    }

    @Example
    @Label("A token older than the TTL is refused as expired; the edge answers it like an unknown one")
    void an_aged_token_is_refused() {
        // password_resets carried no timestamp at all, so a link only ever died by being used. Matched
        // by ADDRESS, such a link outlives the account: after the account closes and the address is
        // registered by someone else, redeeming it sets THAT person's password. The use case says
        // "expired"; the controller answers it exactly like an unknown token, because telling the
        // two apart on the wire would confirm to a stranger that the address has an account.
        Mockito.when(mailedLinkRepository.consumeReset(TOKEN)).thenReturn(
                Optional.of(new MailedLinkRepository.PendingReset(EMAIL, NOW.minus(TTL).minusSeconds(1))));

        assertInstanceOf(ResetPassword.Result.TokenExpired.class, resetPassword.execute(new ResetPassword.Input(() -> TOKEN, STRONG)));

        // consumed all the same: an expired link must not stay redeemable after a failed attempt
        Mockito.verify(mailedLinkRepository).consumeReset(TOKEN);
        Mockito.verify(userRepository, Mockito.never()).updatePassword(Mockito.any(), Mockito.any());
    }

    @Example
    @Label("A new password that breaks the policy is rejected, each rule by its code, naming the policy in force, without consuming the token")
    void weak_password_is_rejected() {
        ResetPassword.Result result = resetPassword.execute(new ResetPassword.Input(() -> TOKEN, WEAK));

        ResetPassword.Result.Rejected rejected = assertInstanceOf(ResetPassword.Result.Rejected.class, result);
        assertAll(
                () -> assertEquals(List.of(PasswordError.MIN_LENGTH_NOT_MET, PasswordError.UPPERCASE_REQUIRED,
                                PasswordError.DIGIT_REQUIRED, PasswordError.SPECIAL_CHAR_REQUIRED),
                        rejected.passwordErrors()),
                () -> assertEquals(POLICY, rejected.policy()),
                () -> Mockito.verify(mailedLinkRepository, Mockito.never()).consumeReset(Mockito.any()),
                () -> Mockito.verify(userRepository, Mockito.never()).updatePassword(Mockito.any(), Mockito.any())
        );
    }

    @Example
    @Label("A blank new password is a code of its own, not an exception, and the token survives it")
    void blank_password_is_a_code() {
        ResetPassword.Result result = resetPassword.execute(new ResetPassword.Input(() -> TOKEN, BLANK));

        ResetPassword.Result.Rejected rejected = assertInstanceOf(ResetPassword.Result.Rejected.class, result);
        assertAll(
                () -> assertEquals(List.of(PasswordError.PASSWORD_BLANK), rejected.passwordErrors()),
                () -> Mockito.verify(mailedLinkRepository, Mockito.never()).consumeReset(Mockito.any())
        );
    }

    @Example
    @Label("A token that cannot be constructed is a named refusal, and nothing is consumed or judged")
    void an_unreadable_token_is_a_refusal() {
        assertAll(
                () -> assertInstanceOf(
                        ResetPassword.Result.UnreadableToken.class,
                        resetPassword.execute(new ResetPassword.Input(() -> new PasswordResetToken(null), STRONG))),
                () -> assertInstanceOf(
                        ResetPassword.Result.UnreadableToken.class,
                        resetPassword.execute(new ResetPassword.Input(() -> new PasswordResetToken("  "), STRONG))));

        Mockito.verifyNoInteractions(mailedLinkRepository);
    }
}
