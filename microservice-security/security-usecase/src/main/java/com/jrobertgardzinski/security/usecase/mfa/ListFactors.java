package com.jrobertgardzinski.security.usecase.mfa;

import com.jrobertgardzinski.security.domain.entity.EnrolledFactor;
import com.jrobertgardzinski.security.domain.repository.EnrolledFactorRepository;
import com.jrobertgardzinski.security.domain.vo.Caller;
import com.jrobertgardzinski.security.domain.vo.FactorType;

import java.util.List;
import java.util.Set;

/** The second factors a caller has, and the ones this deployment offers to enrol. */
public class ListFactors {

    private final EnrolledFactorRepository enrolledFactorRepository;
    private final FactorRegistry factorRegistry;

    public ListFactors(
                    EnrolledFactorRepository enrolledFactorRepository,
                    FactorRegistry factorRegistry) {
        this.enrolledFactorRepository = enrolledFactorRepository;
        this.factorRegistry = factorRegistry;
    }

    public record Factors(List<EnrolledFactor> enrolled, Set<FactorType> offered) {}

    public Factors execute(Caller caller) {

        return new Factors(
                enrolledFactorRepository.findByUser(caller.email()),
                factorRegistry.offered());
    }
}
