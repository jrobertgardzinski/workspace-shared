package com.jrobertgardzinski.security.domain.repository;

import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;
import com.jrobertgardzinski.orchestration.test.database.InMemoryTable;
import com.jrobertgardzinski.security.domain.entity.AuthenticationBlock;
import com.jrobertgardzinski.security.domain.vo.Source;

import java.util.Optional;

/**
 * In-memory authentication blocks, one per source.
 *
 * <p>It rolls back with the database it is given: its rows lie in an {@link InMemoryTable}.
 */
public final class FakeAuthenticationBlockRepository implements AuthenticationBlockRepository {

    private final InMemoryTable<Source, AuthenticationBlock> bySource;

    public FakeAuthenticationBlockRepository(FakeTransactions database) {
        this.bySource = new InMemoryTable<>(database);
    }

    public FakeAuthenticationBlockRepository() {
        this(new FakeTransactions());
    }

    @Override
    public AuthenticationBlock create(AuthenticationBlock authenticationBlock) {
        bySource.put(authenticationBlock.source(), authenticationBlock);
        return authenticationBlock;
    }

    @Override
    public void removeAllFor(Source source) {
        bySource.remove(source);
    }

    @Override
    public Optional<AuthenticationBlock> findBy(Source source) {
        return bySource.find(source);
    }
}
