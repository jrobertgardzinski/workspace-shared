package com.jrobertgardzinski.security.usecase.account;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The store's contract without a database: one running saga per address, an outcome settles the
 * saga it names (or, naming none, the one running for the address), and every latch closes once.
 */
public final class FakeAccountDeletionSagaRepository implements AccountDeletionSagaRepository {

    private record Saga(String email, String state, Instant createdAt) {}

    /** In the order they were opened, so "the last one" is the last entry. */
    private final Map<UUID, Saga> sagas = new LinkedHashMap<>();

    @Override
    public boolean start(UUID sagaId, String email, Instant at) {
        if (isRunning(email)) {
            return false;
        }
        sagas.put(sagaId, new Saga(email, "STARTED", at));
        return true;
    }

    @Override
    public boolean complete(UUID sagaId, String email, Instant at) {
        return settle(sagaId, email, "COMPLETED");
    }

    @Override
    public boolean compensate(UUID sagaId, String email, Instant at) {
        return settle(sagaId, email, "COMPENSATED");
    }

    @Override
    public List<String> compensateOverdue(Instant cutoff, Instant at) {
        List<String> emails = new ArrayList<>();
        for (Map.Entry<UUID, Saga> entry : sagas.entrySet()) {
            Saga saga = entry.getValue();
            if (saga.state().equals("STARTED") && saga.createdAt().isBefore(cutoff)) {
                entry.setValue(new Saga(saga.email(), "COMPENSATED", saga.createdAt()));
                emails.add(saga.email());
            }
        }
        return emails;
    }

    @Override
    public boolean lastSagaWasCompensated(String email) {
        String last = null;
        for (Saga saga : sagas.values()) {
            if (saga.email().equals(email)) {
                last = saga.state();
            }
        }
        return "COMPENSATED".equals(last);
    }

    public boolean isRunning(String email) {
        return sagas.values().stream()
                .anyMatch(saga -> saga.email().equals(email) && saga.state().equals("STARTED"));
    }

    private boolean settle(UUID sagaId, String email, String to) {
        for (Map.Entry<UUID, Saga> entry : sagas.entrySet()) {
            Saga saga = entry.getValue();
            if ((sagaId == null || entry.getKey().equals(sagaId))
                    && saga.email().equals(email) && saga.state().equals("STARTED")) {
                entry.setValue(new Saga(saga.email(), to, saga.createdAt()));
                return true;
            }
        }
        return false;
    }
}
