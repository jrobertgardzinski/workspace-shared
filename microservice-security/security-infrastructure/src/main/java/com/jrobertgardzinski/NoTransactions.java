package com.jrobertgardzinski;

import com.jrobertgardzinski.orchestration.transaction.Transactions;
import io.micronaut.context.annotation.Requires;
import jakarta.inject.Singleton;

import java.util.function.Supplier;

/**
 * The engine when no datasource is configured (in-memory runs and tests): there is no transaction
 * manager on that path, so the work simply runs as it is.
 */
@Singleton
@Requires(missingBeans = javax.sql.DataSource.class)
final class NoTransactions implements Transactions {

    @Override
    public <T> T inTransaction(Supplier<T> work) {
        return work.get();
    }

    @Override
    public <T> T inReadOnlyTransaction(Supplier<T> work) {
        return work.get();
    }
}
