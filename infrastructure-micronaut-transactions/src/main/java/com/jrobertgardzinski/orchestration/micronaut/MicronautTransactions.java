package com.jrobertgardzinski.orchestration.micronaut;

import com.jrobertgardzinski.orchestration.transaction.Transactions;
import com.jrobertgardzinski.orchestration.transaction.VersionConflict;
import io.micronaut.data.exceptions.OptimisticLockException;
import io.micronaut.transaction.TransactionOperations;

import java.util.function.Supplier;

/**
 * {@link Transactions} on Micronaut Data's {@link TransactionOperations}. Its default definition
 * (propagation REQUIRED) is the port's contract: a call made inside an open transaction joins it.
 * A race lost to another transaction, which Micronaut Data reports as
 * {@link OptimisticLockException}, leaves as {@link VersionConflict}.
 *
 * <p>A plain class, not a bean: the service builds it in its factory from the
 * {@code TransactionOperations} its datasource brings, the way it builds everything else.
 */
public final class MicronautTransactions implements Transactions {

    private final TransactionOperations<?> operations;

    public MicronautTransactions(TransactionOperations<?> operations) {
        this.operations = operations;
    }

    @Override
    public <T> T inTransaction(Supplier<T> work) {
        return translated(() -> operations.executeWrite(status -> work.get()));
    }

    @Override
    public <T> T inReadOnlyTransaction(Supplier<T> work) {
        return translated(() -> operations.executeRead(status -> work.get()));
    }

    private static <T> T translated(Supplier<T> call) {
        try {
            return call.get();
        } catch (OptimisticLockException conflict) {
            throw new VersionConflict(conflict.getMessage(), conflict);
        }
    }
}
