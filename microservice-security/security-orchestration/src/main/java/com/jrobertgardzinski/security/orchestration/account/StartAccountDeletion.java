package com.jrobertgardzinski.security.orchestration.account;

import com.jrobertgardzinski.security.domain.vo.token.AccessToken;
import com.jrobertgardzinski.orchestration.AllOrNothing;
import com.jrobertgardzinski.security.usecase.account.ContentPurge;
import com.jrobertgardzinski.security.usecase.account.DeleteAccount;
import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.email.domain.InvalidEmailException;
import com.jrobertgardzinski.email.domain.NormalizedEmail;
import com.jrobertgardzinski.security.domain.repository.SessionRepository;
import com.jrobertgardzinski.security.domain.repository.UserRepository;
import com.jrobertgardzinski.security.domain.vo.AccountClosure;
import com.jrobertgardzinski.security.domain.vo.Caller;
import com.jrobertgardzinski.security.domain.vo.PurgeChoices;
import com.jrobertgardzinski.security.domain.vo.Role;
import com.jrobertgardzinski.security.domain.vo.StepUpAction;
import com.jrobertgardzinski.security.usecase.mfa.SessionElevation;
import com.jrobertgardzinski.security.usecase.roles.RequireRole;

import java.util.function.Supplier;

/**
 * Closes an account (GDPR right to be forgotten): the account locks at once — every session
 * revoked, sign-in refused — and the user's content is asked to go. The final deletion happens
 * only once that purge is done ({@link DeleteAccount}); a purge that never finishes rolls the lock
 * back.
 *
 * <p>This use case does not know, and must not, whether the content lives in other services or in
 * the same process — see {@link ContentPurge}. It states the closure and waits; whether the answer
 * comes back in a millisecond or in eight minutes is the adapter's business.
 */
public final class StartAccountDeletion
        extends AllOrNothing<StartAccountDeletion.Input, StartAccountDeletion.Result> {

    private final UserRepository userRepository;
    private final SessionRepository sessionRepository;
    private final ContentPurge contentPurge;
    private final RequireRole requireRole;
    private final SessionElevation sessionElevation;

    public StartAccountDeletion(
                    UserRepository userRepository,
                    SessionRepository sessionRepository,
                    ContentPurge contentPurge,
                    RequireRole requireRole,
                    SessionElevation sessionElevation) {
        this.userRepository = userRepository;
        this.sessionRepository = sessionRepository;
        this.contentPurge = contentPurge;
        this.requireRole = requireRole;
        this.sessionElevation = sessionElevation;
    }

    public record Input(
            Supplier<Caller> callerCandidate,
            Supplier<AccessToken> accessTokenCandidate,
            Supplier<Email> userCandidate,
            Supplier<PurgeChoices> choicesCandidate) {
    }

    public sealed interface Result {

        /** The caller's own account is locked and its deletion is under way. */
        record OwnAccountClosing() implements Result {}

        /**
         * An administrator closed somebody else's account. Named apart from
         * {@link OwnAccountClosing} for whoever reads the result, and carrying both addresses for
         * the audit line; the wire must answer both alike.
         */
        record SomebodyElsesClosing(Email user, Email administrator) implements Result {}

        /** Not an address the domain can construct. */
        record InvalidEmail() implements Result {}

        record NotAnAdmin() implements Result {}

        /** Too many axes, or an axis or a rule too long to travel. */
        record InvalidPurgeChoices() implements Result {}

        /** Nobody holds the address an administrator named. */
        record NoSuchUser() implements Result {}

        /** The caller has not just re-proved themselves for this action. */
        record StepUpRequired(StepUpAction action) implements Result {}

        /** The caller could not be read: there is nobody to act for. */
        record UnreadableCaller() implements Result {}
    }

    /**
     * The ONE door out of an account, for the person whose account it is and for an administrator
     * closing somebody else's. Which of the two it is comes from the request itself, the address
     * it names against the address of the caller, and everything else follows from that
     * comparison: what must be proven, and whether the caller may say what happens to the content.
     *
     * <ul>
     *   <li><strong>Your own account.</strong> A fresh step-up ({@link StepUpAction#DELETE_ACCOUNT}),
     *       and then everything you ever posted goes. This request IS the right to erasure, and the
     *       grounds on which content may survive such a request are enumerated by law, so any
     *       conditions the request carries are not even read.</li>
     *   <li><strong>Somebody else's.</strong> The ADMIN role on top of the step-up
     *       ({@link StepUpAction#ADMIN_DELETE_ACCOUNT}), because this destroys another person's
     *       account and their content on one press. Nobody is exercising a right here, it is a ban or
     *       house rules, so the caller MAY state a rule per content axis, and it rides the saga.</li>
     * </ul>
     *
     * <p>{@code accessToken} is the bearer token as sent, or null when there was none. The choices
     * are an administrator's decision per content axis; both the axis names and the rules stay
     * opaque here: their vocabulary belongs to the content services, and identity only ferries
     * them.
     */
    @Override
    protected Result execute(Input input) {

        Caller caller;
        try {
            caller = input.callerCandidate().get();
        } catch (IllegalArgumentException unreadable) {
            return new Result.UnreadableCaller();
        }

        Email user;
        try {
            user = input.userCandidate().get();
        } catch (InvalidEmailException invalid) {
            return new Result.InvalidEmail();
        }

        // the same account, by the same rule registration uses to decide two addresses are one
        // person: a caller whose token spells their address differently from the request is still
        // closing their OWN account, and must not be sent down the administrator's road
        boolean ownAccount = NormalizedEmail.of(user).equals(NormalizedEmail.of(caller.email()));

        if (
                ownAccount
        ) {
            // closing an account is irreversible: a live session is not enough, the caller must
            // have just stepped up (the thief of a live session would have to pass the chain too).
            // The choices are not read on this road, and that is the point rather than an
            // omission: a request to be forgotten states no conditions, so there are none to
            // parse, validate or reject.
            if (
                    !sessionElevation.consume(input.accessTokenCandidate(), StepUpAction.DELETE_ACCOUNT)
            ) {
                return new Result.StepUpRequired(
                        StepUpAction.DELETE_ACCOUNT);
            }

            // the CALLER's address is what travels, never the request's: the comparison accepts a
            // different spelling of the same account, and everything downstream (the lock, the
            // saga row, the fact's key) addresses the user by the exact string the account is
            // stored under, which is the one the token carries
            execute(AccountClosure.requestedByOwner(caller.email()));

            return new Result.OwnAccountClosing();
        }

        try {
            requireRole.check(caller, Role.ADMIN);
        } catch (RequireRole.NotAUser | RequireRole.NotAModerator | RequireRole.NotAnAdmin notAnAdmin) {
            return new Result.NotAnAdmin();
        }

        // an over-large or over-wide purge map is a bad request, not a server fault: refused here
        // so it never becomes an unpublishable outbox row, and before the elevation is spent
        PurgeChoices choices;
        try {
            choices = input.choicesCandidate().get();
        } catch (IllegalArgumentException oversized) {
            return new Result.InvalidPurgeChoices();
        }

        // AFTER the role check, so somebody who may not do this at all learns only that. A stolen
        // admin session must prove itself again before destroying a stranger's account, exactly as
        // it must before granting a role.
        if (
                !sessionElevation.consume(input.accessTokenCandidate(), StepUpAction.ADMIN_DELETE_ACCOUNT)
        ) {
            return new Result.StepUpRequired(
                    StepUpAction.ADMIN_DELETE_ACCOUNT);
        }

        // asked before the lock, and only on this road: starting a saga for an address nobody holds
        // would announce a deletion fact the portal then purges content for, and tell an
        // administrator who mistyped that it worked. (On the other road the caller's own account
        // exists by definition: their token was issued for it.)
        if (
                userRepository.findBy(user).isEmpty()
        ) {
            return new Result.NoSuchUser();
        }

        execute(AccountClosure.requestedByAdministrator(user, choices));

        return new Result.SomebodyElsesClosing(
                user,
                caller.email());
    }

    void execute(AccountClosure closure) {

        Email email = closure.target();

        sessionRepository.revokeAllSessions(email);
        userRepository.markPendingDeletion(email);
        contentPurge.begin(closure);
    }
}
