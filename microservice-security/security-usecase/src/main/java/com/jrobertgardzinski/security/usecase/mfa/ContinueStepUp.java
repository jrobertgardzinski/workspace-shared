package com.jrobertgardzinski.security.usecase.mfa;

import com.jrobertgardzinski.security.domain.vo.FactorType;
import com.jrobertgardzinski.security.domain.vo.Caller;
import com.jrobertgardzinski.security.usecase.throttle.SourceThrottle;

import java.util.Optional;

/**
 * The second half of a step-up: a factor proof presented against the ticket {@link StepUp} opened.
 * The chain is walked exactly as a sign-in's is; what completes is an elevation of the session the
 * ticket was opened for, not a new session.
 */
public class ContinueStepUp {

    private final PresentProof presentProof;
    private final StepUpStore store;
    private final SessionElevation elevation;
    private final SourceThrottle sourceThrottle;

    public ContinueStepUp(
                    PresentProof presentProof,
                    StepUpStore store,
                    SessionElevation elevation,
                    SourceThrottle sourceThrottle) {
        this.presentProof = presentProof;
        this.store = store;
        this.elevation = elevation;
        this.sourceThrottle = sourceThrottle;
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
    }

    public Result execute(Caller caller, String ticket, String proof) {

        SourceThrottle.Decision decision = sourceThrottle.check(
                StepUp.windowOf(caller));

        if (
                !decision.allowed()
        ) {
            return new Result.Throttled(
                    decision.retryAfterSeconds());
        }

        if (
                ticket == null ||
                ticket.isBlank() ||
                proof == null ||
                proof.isBlank()
        ) {
            return new Result.MissingTicketOrProof();
        }

        // the session and the action the ticket was opened for, read BEFORE the proof is judged:
        // a chain that completes closes its ticket
        Optional<StepUpStore.StepUpPending> stepUpPending = store.find(ticket);

        PresentProof.Passed passed;
        try {
            passed = presentProof.present(ticket, proof);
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
                    StepUp.windowOf(caller));
            return new Result.Elevated();
        }

        return new Result.FactorRequired(
                ticket,
                passed.chain().currentType(),
                passed.chain().challengeData());
    }
}
