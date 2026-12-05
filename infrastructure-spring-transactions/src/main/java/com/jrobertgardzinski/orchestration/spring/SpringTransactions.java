package com.jrobertgardzinski.orchestration.spring;

import com.jrobertgardzinski.orchestration.transaction.Transactions;
import com.jrobertgardzinski.orchestration.transaction.VersionConflict;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.function.Supplier;

/**
 * {@link Transactions} on Spring's {@link TransactionTemplate}. The template's default propagation
 * (REQUIRED) is the port's contract: a call made inside an open transaction joins it. A race lost
 * to another transaction, which Spring reports as {@link OptimisticLockingFailureException}
 * (JPA's {@code OptimisticLockException} included, once translated), leaves as
 * {@link VersionConflict}.
 */
public final class SpringTransactions implements Transactions {

    private final TransactionTemplate readWrite;
    private final TransactionTemplate readOnly;

    public SpringTransactions(PlatformTransactionManager manager) {
        this.readWrite = new TransactionTemplate(manager);
        this.readOnly = new TransactionTemplate(manager);
        this.readOnly.setReadOnly(true);
    }

    @Override
    public <T> T inTransaction(Supplier<T> work) {
        return translated(() -> readWrite.execute(status -> work.get()));
    }

    @Override
    public <T> T inReadOnlyTransaction(Supplier<T> work) {
        return translated(() -> readOnly.execute(status -> work.get()));
    }

    private static <T> T translated(Supplier<T> call) {
        try {
            return call.get();
        } catch (OptimisticLockingFailureException conflict) {
            throw new VersionConflict(conflict.getMessage(), conflict);
        }
    }
}
