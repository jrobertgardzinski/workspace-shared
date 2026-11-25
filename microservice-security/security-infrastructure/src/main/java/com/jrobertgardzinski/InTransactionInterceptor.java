package com.jrobertgardzinski;

import com.jrobertgardzinski.security.application.TransactionBoundary;
import io.micronaut.aop.InterceptorBean;
import io.micronaut.aop.MethodInterceptor;
import io.micronaut.aop.MethodInvocationContext;
import jakarta.inject.Singleton;

/**
 * Runs an {@link InTransaction} method through the boundary this deployment has: a real
 * transaction when a datasource is configured, a pass-through when the repositories live in
 * memory.
 */
@Singleton
@InterceptorBean(InTransaction.class)
final class InTransactionInterceptor implements MethodInterceptor<Object, Object> {

    private final TransactionBoundary transactionBoundary;

    InTransactionInterceptor(TransactionBoundary transactionBoundary) {
        this.transactionBoundary = transactionBoundary;
    }

    @Override
    public Object intercept(MethodInvocationContext<Object, Object> context) {
        return transactionBoundary.execute(context::proceed);
    }
}
