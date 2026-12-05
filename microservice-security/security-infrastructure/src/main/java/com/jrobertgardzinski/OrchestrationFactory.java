package com.jrobertgardzinski;

import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.orchestration.micronaut.MicronautTransactions;
import com.jrobertgardzinski.orchestration.once.Inbox;
import com.jrobertgardzinski.orchestration.transaction.Transactions;
import io.micrometer.core.instrument.MeterRegistry;
import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Requires;
import io.micronaut.transaction.TransactionOperations;
import jakarta.inject.Singleton;

import javax.sql.DataSource;
import java.sql.Connection;

/**
 * The orchestration layer's machinery: the transaction engine behind the library's port and the
 * runner every scenario goes through. With a datasource (dev, prod) the engine is Micronaut Data's
 * transaction manager; without one, {@link NoTransactions}.
 *
 * <p>The runner's inbox is {@code processed_offboarding_outcomes} (or its in-memory twin): the
 * deletion saga's outcome messages start {@code CompletePurge} and {@code CompensatePurge} once each.
 */
@Factory
class OrchestrationFactory {

    @Singleton
    @Requires(beans = DataSource.class)
    Transactions transactions(TransactionOperations<Connection> operations) {
        return new MicronautTransactions(operations);
    }

    @Singleton
    OrchestrationRunner orchestrationRunner(Transactions transactions, MeterRegistry registry, Inbox inbox) {
        return new OrchestrationRunner(
                transactions,
                new OrchestrationMetrics(registry),
                inbox);
    }
}
