package com.jrobertgardzinski;

import com.jrobertgardzinski.orchestration.Transactions;
import io.micronaut.aop.InterceptorBean;
import io.micronaut.aop.MethodInterceptor;
import io.micronaut.aop.MethodInvocationContext;
import jakarta.inject.Singleton;

/**
 * Runs an {@link InTransaction} method through the {@link Transactions} engine this deployment has:
 * a real transaction when a datasource is configured, a pass-through when the repositories live in
 * memory. It stays until the last scenario behind an endpoint goes through the orchestration
 * runner, which opens the transaction its kind promises by itself.
 */
@Singleton
@InterceptorBean(InTransaction.class)
final class InTransactionInterceptor implements MethodInterceptor<Object, Object> {

    private final Transactions transactions;

    InTransactionInterceptor(Transactions transactions) {
        this.transactions = transactions;
    }

    @Override
    public Object intercept(MethodInvocationContext<Object, Object> context) {
        return transactions.inTransaction(context::proceed);
    }
}
