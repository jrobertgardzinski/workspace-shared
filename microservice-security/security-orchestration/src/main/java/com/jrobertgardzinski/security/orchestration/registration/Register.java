package com.jrobertgardzinski.security.orchestration.registration;

import com.jrobertgardzinski.orchestration.AllOrNothing;
import com.jrobertgardzinski.security.usecase.registration.RegistrationNoticeNotifier;
import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.email.domain.EmailError;
import com.jrobertgardzinski.email.domain.NormalizedEmail;
import com.jrobertgardzinski.email.policy.AdmitEmail;
import com.jrobertgardzinski.password.domain.HashedPassword;
import com.jrobertgardzinski.password.domain.PasswordError;
import com.jrobertgardzinski.password.domain.PlaintextPassword;
import com.jrobertgardzinski.password.policy.CreatePasswordHash;
import com.jrobertgardzinski.password.policy.PasswordPolicy;
import com.jrobertgardzinski.security.domain.entity.User;
import com.jrobertgardzinski.security.domain.repository.EmailAlreadyTakenException;
import com.jrobertgardzinski.security.domain.repository.UserRepository;
import com.jrobertgardzinski.security.domain.vo.IpAddress;
import com.jrobertgardzinski.security.usecase.throttle.SourceThrottle;
import com.jrobertgardzinski.security.usecase.verification.StartEmailVerification;

import java.util.List;
import java.util.function.Supplier;

public final class Register
        extends AllOrNothing<Register.Input, Register.Result> {

    private final UserRepository userRepository;
    private final AdmitEmail admitEmail;
    private final CreatePasswordHash createPasswordHash;
    private final StartEmailVerification startEmailVerification;
    private final RegistrationNoticeNotifier registrationNoticeNotifier;
    private final SourceThrottle sourceThrottle;

    public Register(
                    UserRepository userRepository,
                    AdmitEmail admitEmail,
                    CreatePasswordHash createPasswordHash,
                    StartEmailVerification startEmailVerification,
                    RegistrationNoticeNotifier registrationNoticeNotifier,
                    SourceThrottle sourceThrottle) {
        this.userRepository = userRepository;
        this.admitEmail = admitEmail;
        this.createPasswordHash = createPasswordHash;
        this.startEmailVerification = startEmailVerification;
        this.registrationNoticeNotifier = registrationNoticeNotifier;
        this.sourceThrottle = sourceThrottle;
    }

    public record Input(
            Supplier<Email> emailCandidate,
            Supplier<PlaintextPassword> passwordCandidate,
            Supplier<IpAddress> sourceCandidate) {
    }

    public sealed interface Result {

        record Registered(User user) implements Result {}

        /**
         * The address broke the e-mail policy and the password passed: the rules the address broke,
         * in policy order. The address policy is a boot value the edge already holds.
         */
        record EmailRejected(List<EmailError> emailErrors) implements Result {
            public EmailRejected {
                emailErrors = List.copyOf(emailErrors);
            }
        }

        /**
         * The address passed and the password broke the policy: the rules it broke, and the policy
         * it was judged against, because that policy can change between attempts.
         */
        record PasswordRejected(List<PasswordError> passwordErrors, PasswordPolicy policy) implements Result {
            public PasswordRejected {
                passwordErrors = List.copyOf(passwordErrors);
            }
        }

        /** Both channels at once, so the form shows both in one round. */
        record BothRejected(List<EmailError> emailErrors, List<PasswordError> passwordErrors,
                            PasswordPolicy policy) implements Result {
            public BothRejected {
                emailErrors = List.copyOf(emailErrors);
                passwordErrors = List.copyOf(passwordErrors);
            }
        }

        record EmailAlreadyTaken(Email email) implements Result {}

        /** This source has spent its window; nothing was judged and nothing was hashed. */
        record Throttled(long retryAfterSeconds) implements Result {}

        /** The request came from nowhere this service can name, so it has no window to count in. */
        record UnreadableIpAddress() implements Result {}
    }

    /**
     * A registration as it arrives from outside: counted against its source before the expensive
     * work (it hashes a password and creates an account), judged by
     * {@link #execute(Supplier, Supplier)}, and then the address is written to. A fresh account
     * gets its verification link, because sign-in requires a verified address. A taken address is
     * refused quietly: the caller sees a fresh-looking registration and the address owner is told
     * by mail, a fresh link for one who never verified, a notice for a real account.
     *
     * <p>The account and the mail that makes it usable belong to ONE unit of work. Written apart,
     * anything going wrong between them leaves an account whose owner was never sent a link while
     * every sign-in demands a verified address. Nothing here talks to the mail service
     * synchronously, so there is no slow call to keep out of it.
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

        Result result = execute(input.emailCandidate(), input.passwordCandidate());

        switch (result) {
            case Result.Registered registered ->
                    startEmailVerification.execute(
                            registered.user().email());
            case Result.EmailAlreadyTaken alreadyTaken -> {
                if (
                        userRepository.isVerified(alreadyTaken.email())
                ) {
                    registrationNoticeNotifier.sendAlreadyRegistered(alreadyTaken.email());
                } else {
                    startEmailVerification.execute(alreadyTaken.email());
                }
            }
            // nothing was written, and nothing is mailed: the address may not even be one
            case Result.EmailRejected rejected -> {}
            case Result.PasswordRejected rejected -> {}
            case Result.BothRejected rejected -> {}
            case Result.Throttled throttled -> {}
            case Result.UnreadableIpAddress unreadable -> {}
        }

        return result;
    }

    Result execute(Supplier<Email> emailCandidate, Supplier<PlaintextPassword> passwordCandidate) {

        Email email;
        try {
            email = admitEmail.evaluate(emailCandidate);
        } catch (AdmitEmail.Rejected emailRejected) {
            // the password is judged even when the address already failed: the form shows both
            // channels in one round
            try {
                createPasswordHash.create(passwordCandidate);
            } catch (CreatePasswordHash.Rejected passwordRejected) {
                return new Result.BothRejected(
                        emailRejected.errors(),
                        passwordRejected.errors(),
                        passwordRejected.policy());
            }
            return new Result.EmailRejected(
                    emailRejected.errors());
        }

        // A passing password is hashed here, BEFORE existsBy below: a taken address answers the same
        // 201 as a fresh one, and it must take the same time, or the clock tells the caller what
        // the body hides
        HashedPassword hashedPassword;
        try {
            hashedPassword = createPasswordHash.create(passwordCandidate);
        } catch (CreatePasswordHash.Rejected passwordRejected) {
            return new Result.PasswordRejected(
                    passwordRejected.errors(),
                    passwordRejected.policy());
        }

        if (
                userRepository.existsBy(
                        NormalizedEmail.of(email))
        ) {
            return new Result.EmailAlreadyTaken(email);
        }

        try {
            return new Result.Registered(
                    userRepository.save(
                            new User(email, hashedPassword)));
        } catch (EmailAlreadyTakenException e) {
            // the storage uniqueness check lost the race after our existsBy check passed
            return new Result.EmailAlreadyTaken(email);
        }
    }
}
