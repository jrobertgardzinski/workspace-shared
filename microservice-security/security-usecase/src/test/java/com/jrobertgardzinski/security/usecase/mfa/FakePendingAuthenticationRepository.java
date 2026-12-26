package com.jrobertgardzinski.security.usecase.mfa;

import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;
import com.jrobertgardzinski.orchestration.test.database.InMemoryTable;

import java.util.Optional;
import java.util.UUID;

/**
 * In-memory pending-authentication store for the application-level scenarios.
 *
 * <p>It rolls back with the database it is given: its rows lie in an {@link InMemoryTable}.
 */
public final class FakePendingAuthenticationRepository implements PendingAuthenticationRepository {

    private final InMemoryTable<String, PendingAuthentication> byTicket;

    public FakePendingAuthenticationRepository(FakeTransactions database) {
        this.byTicket = new InMemoryTable<>(database);
    }

    public FakePendingAuthenticationRepository() {
        this(new FakeTransactions());
    }

    @Override
    public String open(PendingAuthentication pending) {
        String ticket = UUID.randomUUID().toString();
        byTicket.put(ticket, pending);
        return ticket;
    }

    @Override
    public Optional<PendingAuthentication> find(String ticket) {
        return byTicket.find(ticket);
    }

    @Override
    public void replace(String ticket, PendingAuthentication pending) {
        byTicket.put(ticket, pending);
    }

    @Override
    public void close(String ticket) {
        byTicket.remove(ticket);
    }
}
