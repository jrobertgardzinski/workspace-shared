package com.jrobertgardzinski.security.orchestration.mfa;

import com.jrobertgardzinski.orchestration.ReadOnly;
import com.jrobertgardzinski.security.domain.repository.EnrolledFactorRepository;
import com.jrobertgardzinski.security.domain.vo.Caller;

/** How many of the caller's recovery codes remain unspent. */
public final class CountUnusedRecoveryCodes
        extends ReadOnly<CountUnusedRecoveryCodes.Input, Integer> {

    private final EnrolledFactorRepository enrolledFactorRepository;

    public CountUnusedRecoveryCodes(EnrolledFactorRepository enrolledFactorRepository) {
        this.enrolledFactorRepository = enrolledFactorRepository;
    }

    public record Input(
            Caller caller) {
    }

    @Override
    protected Integer execute(Input input) {

        return enrolledFactorRepository.unusedRecoveryCodes(input.caller().email());
    }
}
