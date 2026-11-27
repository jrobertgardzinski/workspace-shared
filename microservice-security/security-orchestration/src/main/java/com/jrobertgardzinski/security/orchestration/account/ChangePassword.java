package com.jrobertgardzinski.security.orchestration.account;

import com.jrobertgardzinski.orchestration.AllOrNothing;
import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.security.domain.vo.Caller;
import com.jrobertgardzinski.password.domain.HashedPassword;
import com.jrobertgardzinski.password.domain.PasswordError;
import com.jrobertgardzinski.password.domain.PlaintextPassword;
import com.jrobertgardzinski.password.policy.CreatePasswordHash;
import com.jrobertgardzinski.password.policy.PasswordPolicy;
import com.jrobertgardzinski.security.domain.repository.SessionRepository;
import com.jrobertgardzinski.security.domain.repository.UserRepository;
import com.jrobertgardzinski.security.domain.vo.IpAddress;
import com.jrobertgardzinski.security.usecase.password.VerifyPassword;
import com.jrobertgardzinski.security.usecase.throttle.SourceThrottle;

import java.util.List;
import java.util.function.Supplier;

/**
 * Changes a signed-in user's password: the current password must match, and the new password must
 * meet the policy. The caller's identity comes from their access token: a {@link Caller}, not an
 * address typed into a form.
 *
 * <p><b>Every session goes with the old password, including the caller's own.</b> Sessions are rows
 * unrelated to the password hash, so replacing the hash used to leave every one of them
 * authorizing — and changing a password is what a user does when they suspect somebody else is on
 * their account. The thief's token kept working, and kept rotating itself on {@code /refresh}, for
 * the whole refresh window. {@code revokeAllSessions} runs inside the caller's transaction, so the
 * new hash and the emptied session table commit together. Logging the caller out too is deliberate:
 * telling one live session from another needs the presented token here, and "sign in again with your
 * new password" is a smaller price than guessing which session is the owner's.
 */
public final class ChangePassword
        extends AllOrNothing<ChangePassword.Input, ChangePassword.Result> {

    private final UserRepository userRepository;
    private final VerifyPassword verifyPassword;
    private final CreatePasswordHash createPasswordHash;
    private final SessionRepository sessionRepository;
    private final SourceThrottle sourceThrottle;

    public ChangePassword(
                    UserRepository userRepository,
                    VerifyPassword verifyPassword,
                    CreatePasswordHash createPasswordHash,
                    SessionRepository sessionRepository,
                    SourceThrottle sourceThrottle) {
        this.userRepository = userRepository;
        this.verifyPassword = verifyPassword;
        this.createPasswordHash = createPasswordHash;
        this.sessionRepository = sessionRepository;
        this.sourceThrottle = sourceThrottle;
    }

    public record Input(
            Supplier<Caller> callerCandidate,
            Supplier<PlaintextPassword> currentPasswordCandidate,
            Supplier<PlaintextPassword> newPasswordCandidate,
            Supplier<IpAddress> sourceCandidate) {
    }

    public sealed interface Result {

        record Changed() implements Result {}

        /**
         * A live token, and no account under its address in the {@code UserRepository}: the account
         * has gone from under the session, deleted while the token still worked. Used to be
         * {@code UserNotFound}, a copy of the sign-in's vocabulary, where the same status means a
         * stranger guessed an address; here nobody guessed anything, so the name says what happened.
         */
        record AccountGone() implements Result {}

        record WrongPassword() implements Result {}

        /** The source has guessed too often in its window; nothing was hashed. */
        record Throttled(long retryAfterSeconds) implements Result {}

        /** The request came from nowhere this service can name, so it has no window to count in. */
        record UnreadableIpAddress() implements Result {}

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

        /** The caller could not be read: there is nobody to act for. */
        record UnreadableCaller() implements Result {}
    }

    @Override
    protected Result execute(Input input) {

        Caller caller;
        try {
            caller = input.callerCandidate().get();
        } catch (IllegalArgumentException unreadable) {
            return new Result.UnreadableCaller();
        }

        IpAddress source;
        try {
            source = input.sourceCandidate().get();
        } catch (IllegalArgumentException unreadable) {
            return new Result.UnreadableIpAddress();
        }

        // Authorized is not the same as unlimited. Checking the current password runs a full hash
        // and answers whether the guess was right, so with a stolen access token this is a password
        // oracle — and a hit is a takeover, because changing the password revokes every session
        SourceThrottle.Decision decision = sourceThrottle.check(source);

        if (
                !decision.allowed()
        ) {
            return new Result.Throttled(
                    decision.retryAfterSeconds());
        }

        Email email = caller.email();

        try {
            verifyPassword.verify(email, input.currentPasswordCandidate());
        } catch (VerifyPassword.UserNotFound gone) {
            return new Result.AccountGone();
        } catch (VerifyPassword.WrongPassword wrong) {
            return new Result.WrongPassword();
        }

        HashedPassword hashedPassword;
        try {
            hashedPassword = createPasswordHash.create(input.newPasswordCandidate());
        } catch (CreatePasswordHash.Rejected rejected) {
            return new Result.Rejected(
                    rejected.errors(),
                    rejected.policy());
        }

        userRepository.updatePassword(
                email,
                hashedPassword);

        // the old password's sessions do not survive it
        sessionRepository.revokeAllSessions(email);

        return new Result.Changed();
    }
}
