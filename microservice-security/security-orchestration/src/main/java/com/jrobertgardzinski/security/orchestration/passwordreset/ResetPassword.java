package com.jrobertgardzinski.security.orchestration.passwordreset;

import com.jrobertgardzinski.orchestration.AllOrNothing;
import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.password.domain.HashedPassword;
import com.jrobertgardzinski.password.domain.PasswordError;
import com.jrobertgardzinski.password.domain.PlaintextPassword;
import com.jrobertgardzinski.password.policy.CreatePasswordHash;
import com.jrobertgardzinski.password.policy.PasswordPolicy;
import com.jrobertgardzinski.security.domain.repository.SessionRepository;
import com.jrobertgardzinski.security.domain.repository.MailedLinkRepository;
import com.jrobertgardzinski.security.domain.repository.UserRepository;
import com.jrobertgardzinski.security.domain.vo.token.PasswordResetToken;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Completes a password reset: the new password must meet the policy, the token must match a pending
 * reset, and that reset must still be young enough. The password is validated first so a weak
 * password does not burn the token; then the single-use token is consumed and the user's password
 * hash replaced. This is also how a federated (passwordless) account gains its first password — so
 * the account stops being passwordless and its password starts counting toward the MFA floor.
 *
 * <p>Single use alone was not enough: a reset is matched by ADDRESS, and an address outlives the
 * account that owned it. An unexpiring link e-mailed months ago would still be redeemable after the
 * account closed and the address was registered by someone else — and would then set THAT person's
 * password. An expired token is consumed and refused. This use case names each refusal for what it
 * is; the edge answers all of them alike, because telling "expired" from "unknown" apart on the
 * wire would confirm to a stranger that the address has an account.
 *
 * <p><b>Every session goes with the old password.</b> Sessions are rows unrelated to the password
 * hash, so replacing the hash left them all authorizing — and a reset is what a user reaches for
 * PRECISELY when they believe someone else is on their account. A thief's stolen access token kept
 * working, and kept rotating itself on {@code /refresh}, for the whole refresh window after the
 * victim did the one thing every guide tells them to do. {@code revokeAllSessions} runs in the same
 * transaction as the new hash: either the password changed and no old session survived, or neither
 * happened.
 */
public final class ResetPassword
        extends AllOrNothing<ResetPassword.Input, ResetPassword.Result> {

    private final MailedLinkRepository mailedLinkRepository;
    private final UserRepository userRepository;
    private final CreatePasswordHash createPasswordHash;
    private final SessionRepository sessionRepository;
    private final Duration tokenTtl;
    private final Clock clock;

    public ResetPassword(
                    MailedLinkRepository mailedLinkRepository,
                    UserRepository userRepository,
                    CreatePasswordHash createPasswordHash,
                    SessionRepository sessionRepository,
                    Duration tokenTtl,
                    Clock clock) {
        this.mailedLinkRepository = mailedLinkRepository;
        this.userRepository = userRepository;
        this.createPasswordHash = createPasswordHash;
        this.sessionRepository = sessionRepository;
        this.tokenTtl = tokenTtl;
        this.clock = clock;
    }

    public record Input(
            Supplier<PasswordResetToken> tokenCandidate,
            Supplier<PlaintextPassword> newPasswordCandidate) {
    }

    public sealed interface Result {

        record PasswordReset(Email email) implements Result {}

        record TokenNotFound() implements Result {}

        record TokenExpired() implements Result {}

        record UserNotFound() implements Result {}

        /** Missing or blank: a token that cannot even be constructed is simply not a valid token. */
        record UnreadableToken() implements Result {}

        /**
         * The rules the new password broke, never empty, and the policy it was judged against,
         * because that policy can change between attempts: the password half of what registration
         * answers with.
         */
        record Rejected(List<PasswordError> passwordErrors, PasswordPolicy policy) implements Result {
            public Rejected {
                passwordErrors = List.copyOf(passwordErrors);
            }
        }
    }

    @Override
    protected Result execute(Input input) {

        PasswordResetToken token;
        try {
            token = input.tokenCandidate().get();
        } catch (IllegalArgumentException unreadable) {
            return new Result.UnreadableToken();
        }

        HashedPassword hashedPassword;
        try {
            hashedPassword = createPasswordHash.create(input.newPasswordCandidate());
        } catch (CreatePasswordHash.Rejected rejected) {
            return new Result.Rejected(
                    rejected.errors(),
                    rejected.policy());
        }

        Optional<MailedLinkRepository.PendingReset> pendingReset = mailedLinkRepository.consumeReset(token);

        if (
                pendingReset.isEmpty()
        ) {
            return new Result.TokenNotFound();
        }

        if (
                pendingReset.get().expiration(tokenTtl).hasExpired(clock)
        ) {
            // too old; consumed, so it is spent for good
            return new Result.TokenExpired();
        }

        Email email = pendingReset.get().email();

        if (
                userRepository.findBy(email).isEmpty()
        ) {
            // the account went away between the mail and the click (deleted, or moved to another
            // address). updatePassword would have matched no row and this used to answer "your
            // password has been reset" all the same.
            return new Result.UserNotFound();
        }

        userRepository.updatePassword(
                email,
                hashedPassword);

        // the account now has a password
        userRepository.setPasswordless(email, false);

        // the old password's sessions do not survive it
        sessionRepository.revokeAllSessions(email);

        return new Result.PasswordReset(email);
    }
}
