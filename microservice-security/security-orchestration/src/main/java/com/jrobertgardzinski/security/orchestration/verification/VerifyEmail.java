package com.jrobertgardzinski.security.orchestration.verification;

import com.jrobertgardzinski.orchestration.AllOrNothing;
import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.security.domain.repository.UserRepository;
import com.jrobertgardzinski.security.domain.vo.token.VerificationToken;

import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Completes e-mail verification: a matching, unused token that is still fresh marks the address
 * verified; an unknown, already-used or EXPIRED token is rejected.
 *
 * <p>An expired link is answered exactly like an unknown one, and is spent either way — the same
 * rule the password reset and the e-mail change follow, for the same reason: telling the difference
 * would tell a stranger that a verification for this address was once started. Re-requesting is one
 * click away and costs the requester a fresh mail, which is the intended way back.
 */
public final class VerifyEmail
        extends AllOrNothing<VerifyEmail.Input, VerifyEmail.Result> {

    private final UserRepository userRepository;
    private final Duration tokenTtl;
    private final Clock clock;

    public VerifyEmail(
                    UserRepository userRepository,
                    Duration tokenTtl,
                    Clock clock) {
        this.userRepository = userRepository;
        this.tokenTtl = tokenTtl;
        this.clock = clock;
    }

    public record Input(
            Supplier<VerificationToken> tokenCandidate) {
    }

    public sealed interface Result {

        record Verified(Email email) implements Result {}

        record TokenNotFound() implements Result {}

        record TokenExpired() implements Result {}

        /** Missing or blank: a token that cannot even be constructed is simply not a valid token. */
        record UnreadableToken() implements Result {}
    }

    @Override
    protected Result execute(Input input) {

        VerificationToken token;
        try {
            token = input.tokenCandidate().get();
        } catch (IllegalArgumentException unreadable) {
            return new Result.UnreadableToken();
        }

        Optional<UserRepository.PendingVerification> pendingVerification =
                userRepository.completeVerification(token);

        if (
                pendingVerification.isEmpty()
        ) {
            return new Result.TokenNotFound();
        }

        if (
                pendingVerification.get().expiration(tokenTtl).hasExpired(clock)
        ) {
            // too old; consumed, so it is spent for good
            return new Result.TokenExpired();
        }

        return new Result.Verified(
                pendingVerification.get().email());
    }
}
