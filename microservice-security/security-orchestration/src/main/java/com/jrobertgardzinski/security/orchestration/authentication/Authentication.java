package com.jrobertgardzinski.security.orchestration.authentication;

import com.jrobertgardzinski.orchestration.AllOrNothing;
import com.jrobertgardzinski.security.usecase.authentication.BruteForceGuard;
import com.jrobertgardzinski.security.usecase.authentication.CleanBruteForceRecords;
import com.jrobertgardzinski.security.usecase.authentication.GenerateSession;
import com.jrobertgardzinski.security.usecase.authentication.RequireVerifiedEmail;
import com.jrobertgardzinski.security.usecase.authentication.UpdateBruteForceRecords;
import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.password.domain.PlaintextPassword;
import com.jrobertgardzinski.security.domain.entity.AuthenticationBlock;
import com.jrobertgardzinski.security.domain.entity.EnrolledFactor;
import com.jrobertgardzinski.security.domain.entity.SessionTokens;
import com.jrobertgardzinski.security.domain.entity.User;
import com.jrobertgardzinski.security.domain.repository.EnrolledFactorRepository;
import com.jrobertgardzinski.security.domain.repository.UserRepository;
import com.jrobertgardzinski.security.domain.vo.AuthenticationRequest;
import com.jrobertgardzinski.security.domain.vo.AttemptedAccount;
import com.jrobertgardzinski.security.domain.vo.FactorType;
import com.jrobertgardzinski.security.domain.vo.LockoutSubject;
import com.jrobertgardzinski.security.domain.vo.Source;
import com.jrobertgardzinski.security.usecase.mfa.OpenMfaChain;
import com.jrobertgardzinski.security.usecase.password.VerifyPassword;
import com.jrobertgardzinski.security.usecase.throttle.SourceThrottle;

import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

public final class Authentication
        extends AllOrNothing<Authentication.Input, Authentication.Result> {

    private final BruteForceGuard bruteForceGuard;
    private final VerifyPassword verifyPassword;
    private final UserRepository userRepository;
    private final RequireVerifiedEmail requireVerifiedEmail;
    private final GenerateSession generateSession;
    private final CleanBruteForceRecords cleanBruteForceRecords;
    private final UpdateBruteForceRecords updateBruteForceRecords;
    private final EnrolledFactorRepository enrolledFactorRepository;
    private final OpenMfaChain openMfaChain;
    private final SourceThrottle sourceThrottle;

    public Authentication(
                    BruteForceGuard bruteForceGuard,
                    VerifyPassword verifyPassword,
                    UserRepository userRepository,
                    RequireVerifiedEmail requireVerifiedEmail,
                    GenerateSession generateSession,
                    CleanBruteForceRecords cleanBruteForceRecords,
                    UpdateBruteForceRecords updateBruteForceRecords,
                    EnrolledFactorRepository enrolledFactorRepository,
                    OpenMfaChain openMfaChain,
                    SourceThrottle sourceThrottle) {
        this.bruteForceGuard = bruteForceGuard;
        this.verifyPassword = verifyPassword;
        this.userRepository = userRepository;
        this.requireVerifiedEmail = requireVerifiedEmail;
        this.generateSession = generateSession;
        this.cleanBruteForceRecords = cleanBruteForceRecords;
        this.updateBruteForceRecords = updateBruteForceRecords;
        this.enrolledFactorRepository = enrolledFactorRepository;
        this.openMfaChain = openMfaChain;
        this.sourceThrottle = sourceThrottle;
    }

    public record Input(
            Supplier<Source> sourceCandidate,
            Supplier<Email> emailCandidate,
            Supplier<PlaintextPassword> passwordCandidate) {
    }

    public sealed interface Result {

        record Authenticated(SessionTokens session) implements Result {}

        record Rejected() implements Result {}

        record Blocked(AuthenticationBlock authenticationBlock) implements Result {}

        /** Credentials were correct, but the e-mail address has not been verified yet. */
        record EmailNotVerified() implements Result {}

        /**
         * Link #1 (the password) passed, but the user has enrolled factors: no session yet. The
         * client presents proofs against {@code ticket} until the chain completes; the first
         * factor's challenge (if any) has already been issued.
         */
        record MfaRequired(String ticket, FactorType nextFactor, String challengeData) implements Result {}

        /** The source has started too many sign-ins in its window; nothing was looked up or hashed. */
        record Throttled(long retryAfterSeconds) implements Result {}

        /**
         * No address, no password, or what was sent is neither: nothing to look up, and nothing to
         * charge a failure to.
         */
        record UnreadableCredentials() implements Result {}

        /** The request came from nowhere this service can name, so it has no window to count in. */
        record UnreadableSource() implements Result {}
    }

    /**
     * A sign-in as it arrives from outside: candidates, counted against their source before any of
     * them is read. What it can read it hands to {@link #execute(AuthenticationRequest)}.
     */
    @Override
    protected Result execute(Input input) {

        Source source;
        try {
            source = input.sourceCandidate().get();
        } catch (IllegalArgumentException unreadable) {
            return new Result.UnreadableSource();
        }

        // the per-account guard counts FAILURES and a correct password clears them, so it does not
        // bound how many attempts one source may start — this does
        SourceThrottle.Decision decision = sourceThrottle.check(source.ipAddress());

        if (
                !decision.allowed()
        ) {
            return new Result.Throttled(
                    decision.retryAfterSeconds());
        }

        AuthenticationRequest request;
        try {
            request = new AuthenticationRequest(
                    source,
                    input.emailCandidate().get(),
                    input.passwordCandidate().get());
        } catch (IllegalArgumentException unreadable) {
            return new Result.UnreadableCredentials();
        }

        return execute(request);
    }

    Result execute(AuthenticationRequest request) {

        Source source = request.source();

        // failures are charged to the PAIR: this address against this account. Either half alone is
        // walkable-around — by account, anyone locks out a victim from anywhere; by address, three
        // typos take a whole office down with them.
        LockoutSubject subject = new LockoutSubject(
                source,
                AttemptedAccount.of(request.email()));

        Optional<AuthenticationBlock> authenticationBlock = bruteForceGuard.execute(subject);

        if (
                authenticationBlock.isPresent()
        ) {
            return new Result.Blocked(
                    authenticationBlock.get());
        }

        User user;
        try {
            user = verifyPassword.verify(
                    request.email(),
                    request.plaintextPassword());
        } catch (VerifyPassword.UserNotFound | VerifyPassword.WrongPassword wrongCredentials) {
            // a miss is written down, whichever half was wrong — and a stranger's address came from
            // a form, so they are not told whether the account exists; ChangePassword and StepUp
            // take a Caller instead, and there a missing account is AccountGone
            updateBruteForceRecords.execute(subject);
            return new Result.Rejected();
        }

        // the STORED spelling from here on, not the one that was typed: everything after this — the
        // verified-address check, the factor lookup, the session and every lookup the token later
        // drives — is keyed by an address, and an account that can be reached by two spellings must
        // not be half-reached by one of them
        Email email = user.email();

        if (
                userRepository.isPendingDeletion(email)
        ) {
            // an account locked by a running deletion saga behaves like a wrong password
            updateBruteForceRecords.execute(subject);
            return new Result.Rejected();
        }

        // correct credentials are not a guessing signal, so no brute-force update here
        if (
                !requireVerifiedEmail.isVerified(email)
        ) {
            return new Result.EmailNotVerified();
        }

        // The person got their own password right, so THEIR earlier misses stop counting — this
        // pair's and nobody else's. Clearing the whole address (what this used to do) made one
        // known-good credential an amnesty for everything that address was trying; clearing nothing
        // at all (what it did between P18 poz. 6 and now) left an office locked out over one
        // person's typos. A placed BLOCK is untouched either way: it expires on its own timer.
        cleanBruteForceRecords.execute(subject);

        // link #1 passed. With enrolled factors the session waits until the chain completes; with
        // none it is minted now (unchanged single-factor sign-in).
        List<EnrolledFactor> factors = enrolledFactorRepository.findByUser(email);

        if (
                factors.isEmpty()
        ) {
            return new Result.Authenticated(
                    generateSession.create(email));
        }

        OpenMfaChain.Opened opened = openMfaChain.open(email, factors, source);

        return new Result.MfaRequired(
                opened.ticket(),
                opened.nextFactor(),
                opened.challengeData());
    }
}
