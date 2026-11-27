package com.jrobertgardzinski.security.usecase.verification;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.security.domain.repository.UserRepository;
import com.jrobertgardzinski.security.domain.vo.token.VerificationToken;

/**
 * Mints a single-use token, remembers it against the address, and e-mails the verification link.
 * Re-starting while the address is still unverified simply issues a fresh token: a lost mail
 * costs nothing.
 *
 * <p>Starting a verification resets the address to UNVERIFIED, so whoever calls this must already
 * know the address is not verified: the scenario a stranger reaches asks first, and registration
 * knows it from the account it has just written or found.
 */
public class StartEmailVerification {

    private final UserRepository userRepository;
    private final EmailVerificationNotifier notifier;

    public StartEmailVerification(
                    UserRepository userRepository,
                    EmailVerificationNotifier notifier) {
        this.userRepository = userRepository;
        this.notifier = notifier;
    }

    public void execute(Email email) {

        VerificationToken token = VerificationToken.random();
        userRepository.startVerification(email, token);
        notifier.sendVerificationLink(email, token);
    }
}
