package com.jrobertgardzinski.security.orchestration.mfa;

import com.jrobertgardzinski.security.domain.vo.token.AccessToken;
import com.jrobertgardzinski.orchestration.AllOrNothing;
import com.jrobertgardzinski.security.usecase.mfa.MfaChain;
import com.jrobertgardzinski.security.usecase.mfa.PendingAuthentication;
import com.jrobertgardzinski.security.usecase.mfa.SessionElevation;
import com.jrobertgardzinski.security.usecase.mfa.StepUpRepository;
import com.jrobertgardzinski.security.domain.vo.StepUpRequirement;
import com.jrobertgardzinski.security.domain.vo.StepUpAction;
import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.security.domain.vo.Caller;
import com.jrobertgardzinski.password.domain.PlaintextPassword;
import com.jrobertgardzinski.security.config.mfa.StepUpPolicy;
import com.jrobertgardzinski.security.domain.entity.EnrolledFactor;
import com.jrobertgardzinski.security.domain.repository.EnrolledFactorRepository;
import com.jrobertgardzinski.security.domain.repository.UserRepository;
import com.jrobertgardzinski.security.domain.vo.FactorType;
import com.jrobertgardzinski.security.usecase.password.VerifyPassword;
import com.jrobertgardzinski.security.usecase.throttle.SourceThrottle;

import java.util.List;
import java.util.function.Supplier;

/**
 * Re-proves a caller for a sensitive action. The requirement per action comes from the
 * {@link StepUpPolicy}: {@code NONE} elevates at once; {@code FULL_CHAIN} first re-verifies the
 * password (skipped for a passwordless federated account); then both walk the enrolled factors
 * through the shared {@link MfaChain}. Passing the last factor mints a one-shot
 * {@link SessionElevation} on the caller's access token — the sensitive endpoint consumes it.
 * A caller with no factors and no password step is elevated directly (there is nothing extra to
 * prove beyond the live session).
 *
 * <p><b>Except for FULL_CHAIN.</b> A federated account with no password and no enrolled factor has
 * nothing at all to re-prove with, so "step up" meant "hold a live token" — and FULL_CHAIN is the
 * requirement on exactly the actions that must survive a stolen session: deleting the account,
 * moving it to another address, an admin's levers. Those are refused with
 * {@link Result.NothingToProveWith} until the account carries a factor. SECOND_FACTORS actions are
 * deliberately NOT refused: enrolling a factor is one of them, and refusing it would box the caller
 * out of the very act that frees them — the same reasoning {@code AuthorizationFilter} follows for
 * the MFA floor.
 */
public final class StepUp
        extends AllOrNothing<StepUp.Input, StepUp.Result> {

    private final StepUpPolicy policy;
    private final VerifyPassword verifyPassword;
    private final UserRepository userRepository;
    private final EnrolledFactorRepository enrolledFactorRepository;
    private final MfaChain chain;
    private final StepUpRepository store;
    private final SessionElevation elevation;
    private final SourceThrottle sourceThrottle;

    public StepUp(
                    StepUpPolicy policy,
                    VerifyPassword verifyPassword,
                    UserRepository userRepository,
                    EnrolledFactorRepository enrolledFactorRepository,
                    MfaChain chain,
                    StepUpRepository store,
                    SessionElevation elevation,
                    SourceThrottle sourceThrottle) {
        this.policy = policy;
        this.verifyPassword = verifyPassword;
        this.userRepository = userRepository;
        this.enrolledFactorRepository = enrolledFactorRepository;
        this.chain = chain;
        this.store = store;
        this.elevation = elevation;
        this.sourceThrottle = sourceThrottle;
    }

    public record Input(
            Supplier<Caller> callerCandidate,
            Supplier<StepUpAction> actionCandidate,
            Supplier<AccessToken> accessTokenCandidate,
            Supplier<PlaintextPassword> passwordCandidate) {
    }

    public sealed interface Result {

        record Elevated() implements Result {}

        record FactorRequired(String ticket, FactorType nextFactor, String challengeData) implements Result {}

        record WrongPassword() implements Result {}

        /**
         * A live token, and no account under its address: deleted while the session still worked.
         * Used to be folded into {@code WrongPassword}; a caller is not a stranger guessing an
         * address, so the two are told apart here and the wire can say "sign out" instead of
         * "try again". A federated account has a user row too, so it never lands here.
         */
        record AccountGone() implements Result {}

        /**
         * The caller has nothing this action can be proved with: a federated account with no
         * password and no enrolled factor. Not a refusal of the person — a statement that the door
         * cannot be opened until they have a key.
         */
        record NothingToProveWith() implements Result {}

        /** A name nobody declared: no elevation is minted for something nobody would ever spend. */
        record UnknownAction() implements Result {}

        /** The caller has tried too often in their window; nothing was checked. */
        record Throttled(long retryAfterSeconds) implements Result {}

        /** The caller could not be read: there is nobody to act for. */
        record UnreadableCaller() implements Result {}

        /** The session's token could not be read: there is nothing to mark as re-proven. */
        record UnreadableToken() implements Result {}
    }

    @Override
    protected Result execute(Input input) {

        Caller caller;
        try {
            caller = input.callerCandidate().get();
        } catch (IllegalArgumentException unreadable) {
            return new Result.UnreadableCaller();
        }

        AccessToken accessToken;
        try {
            accessToken = input.accessTokenCandidate().get();
        } catch (IllegalArgumentException unreadable) {
            return new Result.UnreadableToken();
        }

        Email email = caller.email();

        // counted against the CALLER, not the address they come from: keyed on the address, one
        // office shares one budget and one impatient colleague locks the rest out
        SourceThrottle.Decision decision = sourceThrottle.check(
                StepUpRepository.windowOf(caller));

        if (
                !decision.allowed()
        ) {
            return new Result.Throttled(
                    decision.retryAfterSeconds());
        }

        StepUpAction action;
        try {
            action = input.actionCandidate().get();
        } catch (IllegalArgumentException unknown) {
            return new Result.UnknownAction();
        }

        StepUpRequirement requirement = policy.requirementFor(action);

        if (
                requirement == StepUpRequirement.NONE
        ) {
            elevation.elevate(accessToken.value(), action);
            sourceThrottle.forgive(
                    StepUpRepository.windowOf(caller));
            return new Result.Elevated();
        }

        List<EnrolledFactor> enrolled = enrolledFactorRepository.findByUser(email);

        if (
                requirement == StepUpRequirement.FULL_CHAIN &&
                enrolled.isEmpty() &&
                userRepository.isPasswordless(email)
        ) {
            return new Result.NothingToProveWith();
        }

        // The password is proven for FULL_CHAIN, and ALSO when there are no enrolled factors to
        // walk: a requirement other than NONE with an empty factor list used to elevate silently on
        // the live session alone, which turned any non-NONE action into "a stolen token is enough".
        // A passwordless (federated) account has nothing to prove here — its live session is all it
        // ever has — so it keeps the direct elevation.
        boolean mustProvePassword =
                requirement == StepUpRequirement.FULL_CHAIN ||
                enrolled.isEmpty();

        if (
                mustProvePassword &&
                !userRepository.isPasswordless(email)
        ) {
            // No password offered, or a blank one, does not construct, and it answers like a wrong
            // one: VerifyPassword says so.
            try {
                verifyPassword.verify(email, input.passwordCandidate());
            } catch (VerifyPassword.UserNotFound gone) {
                return new Result.AccountGone();
            } catch (VerifyPassword.WrongPassword wrong) {
                return new Result.WrongPassword();
            }
        }

        if (
                enrolled.isEmpty()
        ) {
            // nothing further to prove
            elevation.elevate(accessToken.value(), action);
            sourceThrottle.forgive(
                    StepUpRepository.windowOf(caller));
            return new Result.Elevated();
        }

        PendingAuthentication pending = chain.begin(email, enrolled);
        String ticket = store.open(
                new StepUpRepository.StepUpPending(email, accessToken.value(), action, pending));

        return new Result.FactorRequired(
                ticket,
                enrolled.get(0).type(),
                pending.challengeData());
    }
}
