package com.jrobertgardzinski.security.usecase.mfa;

import com.jrobertgardzinski.security.domain.repository.EnrolledFactorRepository;
import com.jrobertgardzinski.security.domain.vo.Caller;

/** How many of the caller's recovery codes remain unspent. */
public class CountUnusedRecoveryCodes {

    private final EnrolledFactorRepository enrolledFactorRepository;

    public CountUnusedRecoveryCodes(EnrolledFactorRepository enrolledFactorRepository) {
        this.enrolledFactorRepository = enrolledFactorRepository;
    }

    public int execute(Caller caller) {

        return enrolledFactorRepository.unusedRecoveryCodes(caller.email());
    }
}
