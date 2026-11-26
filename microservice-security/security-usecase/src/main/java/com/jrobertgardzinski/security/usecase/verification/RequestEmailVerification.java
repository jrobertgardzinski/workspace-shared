package com.jrobertgardzinski.security.usecase.verification;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.email.domain.InvalidEmailException;
import com.jrobertgardzinski.security.domain.repository.UserRepository;
import com.jrobertgardzinski.security.domain.vo.IpAddress;
import com.jrobertgardzinski.security.domain.vo.token.VerificationToken;
import com.jrobertgardzinski.security.usecase.throttle.SourceThrottle;

import java.util.function.Supplier;

/**
 * Starts e-mail verification: mints a single-use token, remembers it against the address, and
 * e-mails the verification link. Re-requesting while the address is still unverified simply
 * issues a fresh token — a lost mail costs nothing.
 *
 * <p>An ALREADY VERIFIED address is left alone, and that is a security rule, not an optimisation:
 * starting a verification resets the address to unverified, and this use case is reached from a
 * public endpoint that takes any address a stranger types in. Without the guard, one request per
 * victim shuts them out of their own account (sign-in demands a verified address) until they
 * follow a link they never asked for.
 *
 * <p>Two ways in. A stranger's request arrives as candidates and is counted against its source
 * first. Registration, which has just judged the address itself and has a window of its own, asks
 * for the link directly.
 */
public class RequestEmailVerification {

    private final UserRepository userRepository;
    private final EmailVerificationNotifier notifier;
    private final SourceThrottle sourceThrottle;

    public RequestEmailVerification(
                    UserRepository userRepository,
                    EmailVerificationNotifier notifier,
                    SourceThrottle sourceThrottle) {
        this.userRepository = userRepository;
        this.notifier = notifier;
        this.sourceThrottle = sourceThrottle;
    }

    public sealed interface Result {

        record LinkSent() implements Result {}

        /** Nothing to prove, and nothing to take away. */
        record AlreadyVerified() implements Result {}

        /** Not an address at all, so nobody's: nothing was looked up or mailed. */
        record UnreadableEmail() implements Result {}

        /** The request came from nowhere this service can name, so it has no window to count in. */
        record UnreadableIpAddress() implements Result {}

        /** The source has asked too often in its window; nothing was read, looked up or mailed. */
        record Throttled(long retryAfterSeconds) implements Result {}
    }

    public Result execute(Supplier<Email> emailCandidate, Supplier<IpAddress> sourceCandidate) {

        IpAddress source;
        try {
            source = sourceCandidate.get();
        } catch (IllegalArgumentException unreadable) {
            return new Result.UnreadableIpAddress();
        }

        SourceThrottle.Decision decision = sourceThrottle.check(source);

        if (
                !decision.allowed()
        ) {
            return new Result.Throttled(
                    decision.retryAfterSeconds());
        }

        Email email;
        try {
            email = emailCandidate.get();
        } catch (InvalidEmailException unreadable) {
            return new Result.UnreadableEmail();
        }

        return execute(email);
    }

    public Result execute(Email email) {

        if (
                userRepository.isVerified(email)
        ) {
            return new Result.AlreadyVerified();
        }

        VerificationToken token = VerificationToken.random();
        userRepository.startVerification(email, token);
        notifier.sendVerificationLink(email, token);

        return new Result.LinkSent();
    }
}
