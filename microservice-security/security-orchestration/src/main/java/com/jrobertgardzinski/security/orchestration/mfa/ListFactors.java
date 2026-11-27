package com.jrobertgardzinski.security.orchestration.mfa;

import com.jrobertgardzinski.orchestration.ReadOnly;
import com.jrobertgardzinski.security.usecase.mfa.FactorRegistry;
import com.jrobertgardzinski.security.domain.entity.EnrolledFactor;
import com.jrobertgardzinski.security.domain.repository.EnrolledFactorRepository;
import com.jrobertgardzinski.security.domain.vo.Caller;
import com.jrobertgardzinski.security.domain.vo.FactorType;

import java.util.List;
import java.util.Set;

/** The second factors a caller has, and the ones this deployment offers to enrol. */
public final class ListFactors
        extends ReadOnly<ListFactors.Input, ListFactors.Factors> {

    private final EnrolledFactorRepository enrolledFactorRepository;
    private final FactorRegistry factorRegistry;

    public ListFactors(
                    EnrolledFactorRepository enrolledFactorRepository,
                    FactorRegistry factorRegistry) {
        this.enrolledFactorRepository = enrolledFactorRepository;
        this.factorRegistry = factorRegistry;
    }

    public record Factors(List<EnrolledFactor> enrolled, Set<FactorType> offered) {}

    public record Input(
            Caller caller) {
    }

    @Override
    protected Factors execute(Input input) {

        return new Factors(
                enrolledFactorRepository.findByUser(input.caller().email()),
                factorRegistry.offered());
    }
}
