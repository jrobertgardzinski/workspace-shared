package com.jrobertgardzinski.security.usecase.mfa;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;
import com.jrobertgardzinski.orchestration.test.database.InMemoryTable;
import com.jrobertgardzinski.security.domain.vo.FactorType;

import java.util.Optional;

/**
 * In-memory enrolment-challenge store for the application-level scenarios.
 *
 * <p>It rolls back with the database it is given: its rows lie in an {@link InMemoryTable}.
 */
public final class FakeEnrolmentChallengeRepository implements EnrolmentChallengeRepository {

    private final InMemoryTable<String, PendingEnrolment> byKey;

    public FakeEnrolmentChallengeRepository(FakeTransactions database) {
        this.byKey = new InMemoryTable<>(database);
    }

    public FakeEnrolmentChallengeRepository() {
        this(new FakeTransactions());
    }

    @Override
    public void put(Email user, FactorType type, PendingEnrolment enrolment) {
        byKey.put(user.value() + "|" + type.value(), enrolment);
    }

    @Override
    public Optional<PendingEnrolment> get(Email user, FactorType type) {
        return byKey.find(user.value() + "|" + type.value());
    }

    @Override
    public void remove(Email user, FactorType type) {
        byKey.remove(user.value() + "|" + type.value());
    }
}
