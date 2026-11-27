package com.jrobertgardzinski.security.orchestration.mfa;

import com.jrobertgardzinski.orchestration.ReadOnly;
import com.jrobertgardzinski.security.usecase.mfa.FactorRegistry;
import com.jrobertgardzinski.security.domain.entity.EnrolledFactor;
import com.jrobertgardzinski.security.domain.repository.EnrolledFactorRepository;
import com.jrobertgardzinski.security.domain.vo.Caller;
import com.jrobertgardzinski.security.domain.vo.FactorType;

import java.util.function.Supplier;
import java.util.List;
import java.util.Set;

/** The second factors a caller has, and the ones this deployment offers to enrol. */
public final class ListFactors
        extends ReadOnly<ListFactors.Input, ListFactors.Result> {

    private final EnrolledFactorRepository enrolledFactorRepository;
    private final FactorRegistry factorRegistry;

    public ListFactors(
                    EnrolledFactorRepository enrolledFactorRepository,
                    FactorRegistry factorRegistry) {
        this.enrolledFactorRepository = enrolledFactorRepository;
        this.factorRegistry = factorRegistry;
    }

    public record Input(
            Supplier<Caller> callerCandidate) {
    }

    public sealed interface Result {

        record Factors(List<EnrolledFactor> enrolled, Set<FactorType> offered) implements Result {}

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

        return new Result.Factors(
                enrolledFactorRepository.findByUser(caller.email()),
                factorRegistry.offered());
    }
}
