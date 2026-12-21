package com.jrobertgardzinski.security.orchestration.mfa;

import com.jrobertgardzinski.security.domain.vo.token.AccessToken;
import com.jrobertgardzinski.orchestration.AllOrNothing;
import com.jrobertgardzinski.security.usecase.mfa.AuthenticationFactor;
import com.jrobertgardzinski.security.usecase.mfa.EnrolmentChallengeRepository;
import com.jrobertgardzinski.security.usecase.mfa.EnrolmentSetup;
import com.jrobertgardzinski.security.usecase.mfa.FactorRegistry;
import com.jrobertgardzinski.security.usecase.mfa.SessionElevation;
import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.security.domain.vo.Caller;
import com.jrobertgardzinski.security.domain.vo.FactorType;
import com.jrobertgardzinski.security.domain.vo.StepUpAction;

import java.util.Optional;
import java.util.function.Supplier;

/**
 * Begins the enrolment of a new factor for a signed-in user: a code factor sends a code to the
 * target; a possession factor generates a secret and returns what to show — a TOTP
 * {@code otpauth://} URI. Nothing is enrolled yet. A factor cannot be added by merely claiming a
 * target: {@link ConfirmEnrolment} accepts one correct proof and only then persists it, the same
 * verification that guards sign-in.
 */
public final class EnrolFactor
        extends AllOrNothing<EnrolFactor.Input, EnrolFactor.Result> {

    private final FactorRegistry registry;
    private final EnrolmentChallengeRepository pending;
    private final SessionElevation sessionElevation;

    public EnrolFactor(
                    FactorRegistry registry,
                    EnrolmentChallengeRepository pending,
                    SessionElevation sessionElevation) {
        this.registry = registry;
        this.pending = pending;
        this.sessionElevation = sessionElevation;
    }

    public record Input(
            Supplier<Caller> callerCandidate,
            Supplier<AccessToken> accessTokenCandidate,
            Supplier<FactorType> typeCandidate,
            Optional<String> target) {
    }

    public sealed interface Result {

        /** Enrolment begun; {@code display} is shown to the user (a TOTP otpauth URI) or empty (a code was sent). */
        record Started(String display) implements Result {}

        record UnsupportedFactor() implements Result {}

        /** Missing or blank: a factor type that cannot even be constructed. */
        record UnreadableFactorType() implements Result {}

        /** The caller has not just re-proved themselves for this action. */
        record StepUpRequired(StepUpAction action) implements Result {}

        /** The caller could not be read: there is nobody to act for. */
        record UnreadableCaller() implements Result {}
    }

    /**
     * An enrolment as a signed-in person asks for it. {@code accessToken} is the bearer token as
     * sent; building it throws when there was none. {@code target} is where a code factor should
     * send its codes; none is the caller's own address. What passes the gate goes on to
     * {@link #execute(Caller, FactorType, String)}.
     */
    @Override
    protected Result execute(Input input) {

        Caller caller;
        try {
            caller = input.callerCandidate().get();
        } catch (IllegalArgumentException unreadable) {
            return new Result.UnreadableCaller();
        }

        // the type is read BEFORE the elevation is spent: the elevation is one-shot, and a typo in
        // the factor type used to cost the whole step-up chain and then answer "unsupported"
        FactorType type;
        try {
            type = input.typeCandidate().get();
        } catch (IllegalArgumentException unreadable) {
            return new Result.UnreadableFactorType();
        }

        if (
                registry.forType(type).isEmpty()
        ) {
            return new Result.UnsupportedFactor();
        }

        // enrolling a factor rewrites the sign-in chain, so a merely-live (possibly stolen) session
        // must step up first: otherwise a thief adds a factor they hold and locks the owner out.
        // Guarding the start alone is enough: the confirmation needs a pending enrolment, and only
        // a guarded start mints one.
        if (
                !sessionElevation.consume(input.accessTokenCandidate(), StepUpAction.ENROL_FACTOR)
        ) {
            return new Result.StepUpRequired(
                    StepUpAction.ENROL_FACTOR);
        }

        // the e-mail factor's code always goes to the caller's OWN, already verified address, never
        // to a target the request names: a thief would point the codes at their own inbox
        String destination =
                FactorType.EMAIL_CODE.equals(type)
                        ? caller.email().value()
                        : input.target().orElse(caller.email().value());

        return execute(caller, type, destination);
    }

    Result execute(Caller caller, FactorType type, String target) {

        Email user = caller.email();

        Optional<AuthenticationFactor> factor = registry.forType(type);

        if (
                factor.isEmpty()
        ) {
            return new Result.UnsupportedFactor();
        }

        EnrolmentSetup setup = factor.get().beginEnrolment(target);
        pending.put(
                user,
                type,
                EnrolmentChallengeRepository.PendingEnrolment.beginning(
                        setup.secretMaterial(),
                        setup.challenge()));

        return new Result.Started(
                setup.display());
    }
}
