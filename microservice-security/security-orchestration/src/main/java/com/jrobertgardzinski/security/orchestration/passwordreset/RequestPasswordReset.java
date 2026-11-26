package com.jrobertgardzinski.security.orchestration.passwordreset;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.email.domain.InvalidEmailException;
import com.jrobertgardzinski.email.domain.NormalizedEmail;
import com.jrobertgardzinski.orchestration.AllOrNothing;
import com.jrobertgardzinski.security.domain.repository.MailedLinkRepository;
import com.jrobertgardzinski.security.domain.repository.UserRepository;
import com.jrobertgardzinski.security.domain.vo.IpAddress;
import com.jrobertgardzinski.security.domain.vo.token.PasswordResetToken;
import com.jrobertgardzinski.security.usecase.passwordreset.PasswordResetNotifier;
import com.jrobertgardzinski.security.usecase.throttle.SourceThrottle;

import java.util.function.Supplier;

/**
 * Starts a password reset: mints a single-use token, remembers it against the address, and e-mails
 * the reset link. Re-requesting simply issues a fresh token.
 *
 * <p>An address with NO account is left alone, and quietly. It used to be minted and mailed for
 * like any other: a stranger typing addresses into the public endpoint had this service send a
 * "reset your password" mail to every one of them, which is both a mail nobody asked for and a
 * register of addresses somebody was curious about. The caller is told the same thing either way —
 * anti-enumeration lives at the HTTP boundary, and this decides only whether there is anything to
 * reset.
 *
 * <p>The whole request is decided here, so the source is counted first: an attempt costs its
 * source one of the window whatever it carried, an e-mail address nobody can read included.
 *
 * <p>All or nothing: the pending reset and its mail commit together. A reset remembered but never
 * mailed is a live token for the account that its owner does not know exists.
 */
public final class RequestPasswordReset
        extends AllOrNothing<RequestPasswordReset.Input, RequestPasswordReset.Result> {

    private final MailedLinkRepository mailedLinkRepository;
    private final UserRepository userRepository;
    private final PasswordResetNotifier notifier;
    private final SourceThrottle sourceThrottle;

    public RequestPasswordReset(
                    MailedLinkRepository mailedLinkRepository,
                    UserRepository userRepository,
                    PasswordResetNotifier notifier,
                    SourceThrottle sourceThrottle) {
        this.mailedLinkRepository = mailedLinkRepository;
        this.userRepository = userRepository;
        this.notifier = notifier;
        this.sourceThrottle = sourceThrottle;
    }

    public record Input(
            Supplier<Email> emailCandidate,
            Supplier<IpAddress> sourceCandidate) {
    }

    public sealed interface Result {

        record LinkSent() implements Result {}

        /** Nothing to reset, and nobody to write to. */
        record UserNotFound() implements Result {}

        /** Not an address at all, so nobody's: nothing was looked up or mailed. */
        record UnreadableEmail() implements Result {}

        /** The request came from nowhere this service can name, so it has no window to count in. */
        record UnreadableIpAddress() implements Result {}

        /** The source has asked too often in its window; nothing was read, looked up or mailed. */
        record Throttled(long retryAfterSeconds) implements Result {}
    }

    @Override
    protected Result execute(Input input) {

        IpAddress source;
        try {
            source = input.sourceCandidate().get();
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
            email = input.emailCandidate().get();
        } catch (InvalidEmailException unreadable) {
            return new Result.UnreadableEmail();
        }

        if (
                !userRepository.existsBy(
                        NormalizedEmail.of(email))
        ) {
            return new Result.UserNotFound();
        }

        PasswordResetToken token = PasswordResetToken.random();
        mailedLinkRepository.startReset(email, token);
        notifier.sendResetLink(email, token);

        return new Result.LinkSent();
    }
}
