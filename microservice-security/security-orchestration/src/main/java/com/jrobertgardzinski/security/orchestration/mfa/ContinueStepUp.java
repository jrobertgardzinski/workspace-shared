package com.jrobertgardzinski.security.orchestration.mfa;

import com.jrobertgardzinski.orchestration.AllOrNothing;
import com.jrobertgardzinski.security.usecase.mfa.PresentProof;
import com.jrobertgardzinski.security.usecase.mfa.SessionElevation;
import com.jrobertgardzinski.security.usecase.mfa.StepUpRepository;
import com.jrobertgardzinski.security.domain.vo.FactorType;
import com.jrobertgardzinski.security.domain.vo.Caller;
import com.jrobertgardzinski.security.usecase.throttle.SourceThrottle;

import java.util.Optional;
import java.util.function.Supplier;

/**
 * The second half of a step-up: a factor proof presented against the ticket {@link StepUp} opened.
 * The chain is walked exactly as a sign-in's is; what completes is an elevation of the session the
 * ticket was opened for, not a new session.
 */
public final class ContinueStepUp
        extends AllOrNothing<ContinueStepUp.Input, ContinueStepUp.Result> {

    private final PresentProof presentProof;
    private final StepUpRepository store;
    private final SessionElevation elevation;
    private final SourceThrottle sourceThrottle;

    public ContinueStepUp(
                    PresentProof presentProof,
                    StepUpRepository store,
                    SessionElevation elevation,
                    SourceThrottle sourceThrottle) {
        this.presentProof = presentProof;
        this.store = store;
        this.elevation = elevation;
        this.sourceThrottle = sourceThrottle;
    }

    public record Input(
            Supplier<Caller> callerCandidate,
            Optional<String> ticket,
            Optional<String> proof) {
    }

    public sealed interface Result {

        record Elevated() implements Result {}

        record FactorRequired(String ticket, FactorType nextFactor, String challengeData) implements Result {}

        record WrongProof(int attemptsLeft) implements Result {}

        record TooManyAttempts() implements Result {}

        record InvalidTicket() implements Result {}

        /** No ticket or no proof: nothing to present and nothing to present it against. */
        record MissingTicketOrProof() implements Result {}

        /** The caller has tried too often in their window, the one the first step counts in too. */
        record Throttled(long retryAfterSeconds) implements Result {}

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

        SourceThrottle.Decision decision = sourceThrottle.check(
                StepUpRepository.windowOf(caller));

        if (
                !decision.allowed()
        ) {
            return new Result.Throttled(
                    decision.retryAfterSeconds());
        }

        Optional<String> ticket = input.ticket().filter(text -> !text.isBlank());
        Optional<String> proof = input.proof().filter(text -> !text.isBlank());

        if (
                ticket.isEmpty() ||
                proof.isEmpty()
        ) {
            return new Result.MissingTicketOrProof();
        }

        // the session and the action the ticket was opened for, read BEFORE the proof is judged:
        // a chain that completes closes its ticket
        Optional<StepUpRepository.StepUpPending> stepUpPending = store.find(ticket.get());

        PresentProof.Passed passed;
        try {
            passed = presentProof.present(ticket.get(), proof.get());
        } catch (PresentProof.InvalidTicket invalidTicket) {
            return new Result.InvalidTicket();
        } catch (PresentProof.TooManyAttempts tooManyAttempts) {
            return new Result.TooManyAttempts();
        } catch (PresentProof.WrongProof wrongProof) {
            return new Result.WrongProof(
                    wrongProof.chain().attemptsLeft());
        }

        if (
                stepUpPending.isEmpty()
        ) {
            return new Result.InvalidTicket();
        }

        if (
                passed.chainCompleted()
        ) {
            elevation.elevate(
                    stepUpPending.get().accessToken(),
                    stepUpPending.get().action());
            sourceThrottle.forgive(
                    StepUpRepository.windowOf(caller));
            return new Result.Elevated();
        }

        return new Result.FactorRequired(
                ticket.get(),
                passed.chain().currentType(),
                passed.chain().challengeData());
    }
}
