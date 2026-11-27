package com.jrobertgardzinski.security.orchestration.mfa;

import com.jrobertgardzinski.orchestration.ReadOnly;
import com.jrobertgardzinski.security.domain.repository.EnrolledFactorRepository;
import com.jrobertgardzinski.security.domain.vo.Caller;

import java.util.function.Supplier;

/** How many of the caller's recovery codes remain unspent. */
public final class CountUnusedRecoveryCodes
        extends ReadOnly<CountUnusedRecoveryCodes.Input, CountUnusedRecoveryCodes.Result> {

    private final EnrolledFactorRepository enrolledFactorRepository;

    public CountUnusedRecoveryCodes(EnrolledFactorRepository enrolledFactorRepository) {
        this.enrolledFactorRepository = enrolledFactorRepository;
    }

    public record Input(
            Supplier<Caller> callerCandidate) {
    }

    public sealed interface Result {

        record Unused(int count) implements Result {}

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

        return new Result.Unused(
                enrolledFactorRepository.unusedRecoveryCodes(caller.email()));
    }
}
