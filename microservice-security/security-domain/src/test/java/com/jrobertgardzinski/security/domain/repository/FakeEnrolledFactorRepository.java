package com.jrobertgardzinski.security.domain.repository;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;
import com.jrobertgardzinski.orchestration.test.database.InMemoryTable;
import com.jrobertgardzinski.security.domain.entity.EnrolledFactor;
import com.jrobertgardzinski.security.domain.vo.FactorType;

import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * In-memory enrolled-factor repository for the application-level scenarios.
 *
 * <p>It rolls back with the database it is given: its rows lie in {@link InMemoryTable}s, and each
 * row (a user's factors, a user's recovery codes) is an immutable value replaced on every change, so
 * the table's shallow copy is a real snapshot.
 */
public final class FakeEnrolledFactorRepository implements EnrolledFactorRepository {

    /** email -> that user's factors, in the order they were enrolled */
    private final InMemoryTable<String, List<EnrolledFactor>> byUser;

    /** email -> (recovery code hash -> spent?) */
    private final InMemoryTable<String, Map<String, Boolean>> recoveryCodesByUser;

    public FakeEnrolledFactorRepository(FakeTransactions database) {
        this.byUser = new InMemoryTable<>(database);
        this.recoveryCodesByUser = new InMemoryTable<>(database);
    }

    public FakeEnrolledFactorRepository() {
        this(new FakeTransactions());
    }

    @Override
    public List<EnrolledFactor> findByUser(Email userEmail) {
        return byUser.find(userEmail.value()).orElse(List.of()).stream()
                .sorted(Comparator.comparingInt(EnrolledFactor::order))
                .toList();
    }

    @Override
    public void enrol(EnrolledFactor factor) {
        List<EnrolledFactor> others = factorsOf(factor.userEmail().value()).stream()
                .filter(f -> !f.type().equals(factor.type()))
                .toList();
        byUser.put(factor.userEmail().value(), Stream.concat(others.stream(), Stream.of(factor)).toList());
    }

    @Override
    public void remove(Email userEmail, FactorType type) {
        byUser.find(userEmail.value()).ifPresent(factors -> byUser.put(userEmail.value(),
                factors.stream().filter(f -> !f.type().equals(type)).toList()));
    }

    @Override
    public void removeAll(Email userEmail) {
        byUser.remove(userEmail.value());
    }

    @Override
    public void reassign(Email fromEmail, Email toEmail) {
        // spent flags move with the codes, same as the JDBC adapter
        recoveryCodesByUser.find(fromEmail.value()).ifPresent(movingCodes -> {
            recoveryCodesByUser.remove(fromEmail.value());
            recoveryCodesByUser.put(toEmail.value(), movingCodes);
        });
        List<EnrolledFactor> moving = byUser.find(fromEmail.value()).orElse(null);
        if (moving == null) {
            return;
        }
        byUser.remove(fromEmail.value());
        byUser.put(toEmail.value(), moving.stream()
                .map(f -> new EnrolledFactor(toEmail, f.type(), f.label(), f.order(),
                        fromEmail.value().equals(f.secretMaterial()) ? toEmail.value() : f.secretMaterial()))
                .toList());
    }

    @Override
    public void replaceRecoveryCodes(Email userEmail, List<String> codeHashes) {
        Map<String, Boolean> fresh = new HashMap<>();
        codeHashes.forEach(hash -> fresh.put(hash, Boolean.FALSE));
        recoveryCodesByUser.put(userEmail.value(), Map.copyOf(fresh));
    }

    @Override
    public boolean consumeRecoveryCode(Email userEmail, String codeHash) {
        Map<String, Boolean> codes = recoveryCodesByUser.find(userEmail.value()).orElse(null);
        // the unused->used flip is the single-use guarantee, same as the JDBC UPDATE
        if (codes == null || !Boolean.FALSE.equals(codes.get(codeHash))) {
            return false;
        }
        Map<String, Boolean> spent = new HashMap<>(codes);
        spent.put(codeHash, Boolean.TRUE);
        recoveryCodesByUser.put(userEmail.value(), Map.copyOf(spent));
        return true;
    }

    @Override
    public int unusedRecoveryCodes(Email userEmail) {
        return (int) recoveryCodesByUser.find(userEmail.value()).orElse(Map.of())
                .values().stream().filter(spent -> !spent).count();
    }

    @Override
    public void purge(Email userEmail) {
        byUser.remove(userEmail.value());
        recoveryCodesByUser.remove(userEmail.value());
    }

    private List<EnrolledFactor> factorsOf(String email) {
        return byUser.find(email).orElse(List.of());
    }
}
