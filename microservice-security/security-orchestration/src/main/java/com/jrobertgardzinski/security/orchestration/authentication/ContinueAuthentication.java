package com.jrobertgardzinski.security.orchestration.authentication;

import com.jrobertgardzinski.orchestration.AllOrNothing;
import com.jrobertgardzinski.security.usecase.authentication.AccountStillSignsIn;
import com.jrobertgardzinski.security.usecase.authentication.GenerateSession;
import com.jrobertgardzinski.security.usecase.authentication.UpdateBruteForceRecords;
import com.jrobertgardzinski.security.domain.entity.SessionTokens;
import com.jrobertgardzinski.security.domain.vo.FactorType;
import com.jrobertgardzinski.security.domain.vo.IpAddress;
import com.jrobertgardzinski.security.usecase.mfa.PendingAuthentication;
import com.jrobertgardzinski.security.usecase.mfa.PresentProof;
import com.jrobertgardzinski.security.usecase.throttle.SourceThrottle;

import java.util.Optional;
import java.util.function.Supplier;

/**
 * Drives a sign-in that is past link #1 through its remaining factors, one proof at a time. Lives
 * in the authentication package so it can mint the session through the same {@link GenerateSession}
 * the password path uses — the session is identical however the chain was walked. A wrong proof
 * costs an attempt AND is written down against the same pair a wrong password is — this address
 * against this account, which is why the chain remembers where it began;
 * running out, or an unknown/expired ticket, ends the attempt.
 */
public final class ContinueAuthentication
        extends AllOrNothing<ContinueAuthentication.Input, ContinueAuthentication.Result> {

    private final PresentProof presentProof;
    private final GenerateSession generateSession;
    private final AccountStillSignsIn accountStillSignsIn;
    private final UpdateBruteForceRecords updateBruteForceRecords;
    private final SourceThrottle sourceThrottle;

    public ContinueAuthentication(
                    PresentProof presentProof,
                    GenerateSession generateSession,
                    AccountStillSignsIn accountStillSignsIn,
                    UpdateBruteForceRecords updateBruteForceRecords,
                    SourceThrottle sourceThrottle) {
        this.presentProof = presentProof;
        this.generateSession = generateSession;
        this.accountStillSignsIn = accountStillSignsIn;
        this.updateBruteForceRecords = updateBruteForceRecords;
        this.sourceThrottle = sourceThrottle;
    }

    public record Input(
            Optional<String> ticket,
            Optional<String> proof,
            Supplier<IpAddress> sourceCandidate) {
    }

    /**
     * The outcome of presenting a factor proof against a sign-in in flight: the chain completed (here
     * is the session), another factor is now due, the proof was wrong (this many tries left), too many
     * wrong proofs tore the ticket down, or the ticket is unknown/expired.
     */
    public sealed interface Result {

        record Completed(SessionTokens session) implements Result {}

        record NextFactor(FactorType type, String challengeData) implements Result {}

        record WrongProof(int attemptsLeft) implements Result {}

        record TooManyAttempts() implements Result {}

        record InvalidTicket() implements Result {}

        /** The source has tried too often in its window; the same window the password step counts in. */
        record Throttled(long retryAfterSeconds) implements Result {}

        /** No ticket or no proof: nothing to present and nothing to present it against. */
        record MissingTicketOrProof() implements Result {}

        /** The request came from nowhere this service can name, so it has no window to count in. */
        record UnreadableIpAddress() implements Result {}
    }

    /**
     * A proof as it arrives from outside, counted against its source before it is looked at. What
     * it can present it hands to {@link #execute(String, String)}.
     */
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

        Optional<String> ticket = input.ticket().filter(text -> !text.isBlank());
        Optional<String> proof = input.proof().filter(text -> !text.isBlank());

        if (
                ticket.isEmpty() ||
                proof.isEmpty()
        ) {
            return new Result.MissingTicketOrProof();
        }

        return execute(ticket.get(), proof.get());
    }

    Result execute(String ticket, String proof) {

        PresentProof.Passed passed;
        try {
            passed = presentProof.present(ticket, proof);
        } catch (PresentProof.InvalidTicket invalidTicket) {
            return new Result.InvalidTicket();
        } catch (PresentProof.TooManyAttempts tooManyAttempts) {
            updateBruteForceRecords.execute(tooManyAttempts.chain());
            return new Result.TooManyAttempts();
        } catch (PresentProof.WrongProof wrongProof) {
            updateBruteForceRecords.execute(wrongProof.chain());
            return new Result.WrongProof(
                    wrongProof.chain().attemptsLeft());
        }

        PendingAuthentication chain = passed.chain();

        if (
                passed.chainCompleted()
        ) {
            // the chain proved the PERSON; whether the ACCOUNT still signs in is a separate question,
            // and link #1's answer to it is as old as the chain took to walk. A deletion requested
            // after the password step used to be answered with a brand-new session.
            if (
                    !accountStillSignsIn.isTrueOf(chain.email())
            ) {
                return new Result.InvalidTicket();
            }

            return new Result.Completed(
                    generateSession.create(chain.email()));
        }

        return new Result.NextFactor(
                chain.currentType(),
                chain.challengeData());
    }
}
