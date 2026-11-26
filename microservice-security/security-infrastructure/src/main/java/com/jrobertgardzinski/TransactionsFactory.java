package com.jrobertgardzinski;

import com.jrobertgardzinski.orchestration.Transactions;
import com.jrobertgardzinski.orchestration.micronaut.MicronautTransactions;
import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Requires;
import io.micronaut.transaction.TransactionOperations;
import jakarta.inject.Singleton;

import javax.sql.DataSource;
import java.sql.Connection;

/**
 * The transaction engine behind the orchestration library's port. With a datasource (dev, prod) it
 * is Micronaut Data's transaction manager; without one, {@link NoTransactions}.
 */
@Factory
class TransactionsFactory {

    @Singleton
    @Requires(beans = DataSource.class)
    Transactions transactions(TransactionOperations<Connection> operations) {
        return new MicronautTransactions(operations);
    }
}
