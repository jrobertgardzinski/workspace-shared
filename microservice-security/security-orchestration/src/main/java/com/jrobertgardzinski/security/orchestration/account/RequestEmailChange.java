package com.jrobertgardzinski.security.orchestration.account;

import com.jrobertgardzinski.security.domain.vo.token.AccessToken;
import com.jrobertgardzinski.orchestration.AllOrNothing;
import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.security.domain.vo.Caller;
import com.jrobertgardzinski.email.domain.EmailError;
import com.jrobertgardzinski.email.domain.InvalidEmailException;
import com.jrobertgardzinski.email.domain.NormalizedEmail;
import com.jrobertgardzinski.email.policy.AdmitEmail;
import com.jrobertgardzinski.security.usecase.verification.EmailVerificationNotifier;
import com.jrobertgardzinski.security.domain.repository.MailedLinkRepository;
import com.jrobertgardzinski.security.domain.repository.UserRepository;
import com.jrobertgardzinski.security.domain.vo.EmailChange;
import com.jrobertgardzinski.security.domain.vo.StepUpAction;
import com.jrobertgardzinski.security.domain.vo.token.VerificationToken;
import com.jrobertgardzinski.security.usecase.mfa.SessionElevation;
import com.jrobertgardzinski.security.usecase.registration.RegistrationNoticeNotifier;

import java.util.List;
import java.util.function.Supplier;


/**
 * Starts an email change for a signed-in user: refuses an address this deployment does not admit,
 * refuses one that is already taken, and otherwise mints a verification token, remembers the
 * pending change, and e-mails the link to the new address (ownership must be proven before the
 * change takes effect).
 *
 * <p>The e-mail policy is asked FIRST, and asked here rather than only at registration: the two
 * questions are the same question. A deployment that admits only company addresses, or refuses
 * disposable ones, was letting an account walk out of that rule the moment it existed — the change
 * takes roles, factors and federated links with it. The refusal carries the broken rules and the
 * policy in force, the same shape registration answers with.
 */
public final class RequestEmailChange
        extends AllOrNothing<RequestEmailChange.Input, RequestEmailChange.Result> {

    private final UserRepository userRepository;
    private final MailedLinkRepository mailedLinkRepository;
    private final EmailVerificationNotifier notifier;
    private final AdmitEmail admitEmail;
    private final SessionElevation sessionElevation;
    private final RegistrationNoticeNotifier registrationNoticeNotifier;

    public RequestEmailChange(
                    UserRepository userRepository,
                    MailedLinkRepository mailedLinkRepository,
                    EmailVerificationNotifier notifier,
                    AdmitEmail admitEmail,
                    SessionElevation sessionElevation,
                    RegistrationNoticeNotifier registrationNoticeNotifier) {
        this.userRepository = userRepository;
        this.mailedLinkRepository = mailedLinkRepository;
        this.notifier = notifier;
        this.admitEmail = admitEmail;
        this.sessionElevation = sessionElevation;
        this.registrationNoticeNotifier = registrationNoticeNotifier;
    }

    public record Input(
            Supplier<Caller> callerCandidate,
            Supplier<AccessToken> accessTokenCandidate,
            Supplier<Email> newEmailCandidate) {
    }

    /**
     * Outcome of {@link RequestEmailChange}: a verification link was sent to the new address, that
     * address is already taken, or the address is one this deployment does not admit at all.
     */
    public sealed interface Result {

        record Requested() implements Result {}

        /**
         * Somebody holds the address. Named apart from {@link Requested} for whoever reads the
         * result; the wire must answer both alike. The address owner has been told by mail.
         */
        record EmailTaken() implements Result {}

        /** Not an address the domain can construct. */
        record InvalidEmail() implements Result {}

        /** The caller has not just re-proved themselves for this action. */
        record StepUpRequired(StepUpAction action) implements Result {}

        /**
         * The address broke the e-mail policy: the rules it broke, exactly as registration reports
         * them, so one client renders both refusals with one piece of code. The policy itself is a
         * boot value the edge already holds.
         */
        record Rejected(List<EmailError> emailErrors) implements Result {}

        /** The caller could not be read: there is nobody to act for. */
        record UnreadableCaller() implements Result {}
    }

    /** {@code accessToken} is the bearer token as sent; building it throws when there was none. */
    @Override
    protected Result execute(Input input) {

        Caller caller;
        try {
            caller = input.callerCandidate().get();
        } catch (IllegalArgumentException unreadable) {
            return new Result.UnreadableCaller();
        }

        Email currentEmail = caller.email();

        // the address is read BEFORE the elevation is spent: the elevation is one-shot, and a typo
        // in the new address used to cost the whole step-up chain and then answer "invalid"
        Email newEmail;
        try {
            newEmail = input.newEmailCandidate().get();
        } catch (InvalidEmailException invalid) {
            return new Result.InvalidEmail();
        }

        // moving the address moves the account, and the confirmation lands in the NEW mailbox — so
        // a thief with a live session could walk off with the whole account and the owner would
        // learn about it from a notice. Guarded where the change STARTS; the confirmation itself
        // still needs the token mailed to that new address.
        if (
                !sessionElevation.consume(input.accessTokenCandidate(), StepUpAction.CHANGE_EMAIL)
        ) {
            return new Result.StepUpRequired(
                    StepUpAction.CHANGE_EMAIL);
        }

        // the same question Register asks of a new address, asked again of the one an account wants
        // to move to: a closed shop that only checks at registration is not closed
        try {
            admitEmail.evaluate(newEmail);
        } catch (AdmitEmail.Rejected rejected) {
            return new Result.Rejected(
                    rejected.errors());
        }

        if (
                userRepository.existsBy(
                        NormalizedEmail.of(newEmail))
        ) {
            // quiet refusal: the caller sees a fresh request; the address owner is told by mail
            registrationNoticeNotifier.sendAlreadyRegistered(newEmail);

            return new Result.EmailTaken();
        }

        VerificationToken token = VerificationToken.random();
        mailedLinkRepository.startChange(
                new EmailChange(currentEmail, newEmail),
                token);
        notifier.sendVerificationLink(newEmail, token);

        return new Result.Requested();
    }
}
