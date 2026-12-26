package com.jrobertgardzinski.security.usecase.account;

import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;
import com.jrobertgardzinski.orchestration.test.database.InMemoryTable;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The store's contract without a database: one running saga per address, an outcome settles the
 * saga it names (or, naming none, the one running for the address), and every latch closes once.
 *
 * <p>It rolls back with the database it is given: its rows lie in an {@link InMemoryTable}.
 */
public final class FakeAccountDeletionSagaRepository implements AccountDeletionSagaRepository {

    private record Saga(String email, String state, Instant createdAt) {}

    /** In the order they were opened, so "the last one" is the last entry. */
    private final InMemoryTable<UUID, Saga> sagas;

    public FakeAccountDeletionSagaRepository(FakeTransactions database) {
        this.sagas = new InMemoryTable<>(database);
    }

    public FakeAccountDeletionSagaRepository() {
        this(new FakeTransactions());
    }

    @Override
    public boolean start(UUID sagaId, String email, Instant at) {
        if (isRunning(email)) {
            return false;
        }
        sagas.put(sagaId, new Saga(email, "STARTED", at));
        return true;
    }

    @Override
    public boolean complete(Optional<UUID> sagaId, String email, Instant at) {
        return settle(sagaId, email, "COMPLETED");
    }

    @Override
    public boolean compensate(Optional<UUID> sagaId, String email, Instant at) {
        return settle(sagaId, email, "COMPENSATED");
    }

    @Override
    public List<String> compensateOverdue(Instant cutoff, Instant at) {
        List<String> emails = new ArrayList<>();
        for (Map.Entry<UUID, Saga> entry : sagas.snapshot().entrySet()) {
            Saga saga = entry.getValue();
            if (saga.state().equals("STARTED") && saga.createdAt().isBefore(cutoff)) {
                sagas.put(entry.getKey(), new Saga(saga.email(), "COMPENSATED", saga.createdAt()));
                emails.add(saga.email());
            }
        }
        return emails;
    }

    @Override
    public boolean lastSagaWasCompensated(String email) {
        String last = null;
        for (Saga saga : sagas.all()) {
            if (saga.email().equals(email)) {
                last = saga.state();
            }
        }
        return "COMPENSATED".equals(last);
    }

    public boolean isRunning(String email) {
        return sagas.all().stream()
                .anyMatch(saga -> saga.email().equals(email) && saga.state().equals("STARTED"));
    }

    private boolean settle(Optional<UUID> sagaId, String email, String to) {
        for (Map.Entry<UUID, Saga> entry : sagas.snapshot().entrySet()) {
            Saga saga = entry.getValue();
            if ((sagaId.isEmpty() || entry.getKey().equals(sagaId.get()))
                    && saga.email().equals(email) && saga.state().equals("STARTED")) {
                sagas.put(entry.getKey(), new Saga(saga.email(), to, saga.createdAt()));
                return true;
            }
        }
        return false;
    }
}
