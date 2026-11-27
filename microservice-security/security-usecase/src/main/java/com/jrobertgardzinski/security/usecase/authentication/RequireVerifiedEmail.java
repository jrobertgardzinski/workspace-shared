package com.jrobertgardzinski.security.usecase.authentication;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.security.domain.repository.UserRepository;

/**
 * Gate applied after the credentials check out: only a verified e-mail address may sign in. Keeps
 * an unverified (possibly hijacked-at-registration) address from becoming a working account.
 */
public class RequireVerifiedEmail {

    private final UserRepository userRepository;

    public RequireVerifiedEmail(UserRepository userRepository) {
        this.userRepository = userRepository;
    }

    public boolean isVerified(Email email) {
        return userRepository.isVerified(email);
    }
}
