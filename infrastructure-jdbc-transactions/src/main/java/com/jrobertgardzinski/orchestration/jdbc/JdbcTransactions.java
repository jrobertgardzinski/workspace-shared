package com.jrobertgardzinski.orchestration.jdbc;

import com.jrobertgardzinski.orchestration.transaction.Transactions;
import com.jrobertgardzinski.orchestration.transaction.VersionConflict;

import javax.sql.DataSource;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Set;
import java.util.function.Supplier;

/**
 * {@link Transactions} on plain JDBC, for a service with no transaction engine of its own (Helidon
 * SE): the open transaction is one {@link Connection}, held for the thread that opened it.
 *
 * <ul>
 *   <li>A nested call joins the open transaction (propagation REQUIRED, the port's contract).</li>
 *   <li>The adapters do not get the raw {@link DataSource}: they get {@link #dataSource()}, which
 *       inside a transaction hands out the transaction's connection, and outside one a connection
 *       of the pool's that commits each statement alone. So an adapter written as "get a
 *       connection, run a statement, close it" needs no change to join the scenario's transaction.
 *       Its {@code close()} leaves the transaction open; its own {@code commit}, {@code rollback}
 *       or {@code setAutoCommit} is refused, because the transaction is the runner's to end.</li>
 *   <li>A race lost to another transaction, which Postgres reports as a serialization failure
 *       ({@code 40001}) or a deadlock ({@code 40P01}), leaves as {@link VersionConflict}, which the
 *       runner retries. Any other failure leaves unchanged, after the rollback.</li>
 * </ul>
 */
public final class JdbcTransactions implements Transactions {

    /** The database refused to begin or end a transaction. */
    public static final class TransactionFailed extends RuntimeException {

        TransactionFailed(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** What Postgres answers when another transaction won the race. */
    private static final Set<String> LOST_RACE = Set.of("40001", "40P01");

    /** What only the transaction's owner may do with its connection. */
    private static final Set<String> OWNERS_ONLY = Set.of("commit", "rollback", "setAutoCommit");

    private final DataSource pool;
    private final ThreadLocal<Connection> open = new ThreadLocal<>();
    private final DataSource transactionAware;

    public JdbcTransactions(DataSource pool) {
        this.pool = pool;
        this.transactionAware = new TransactionAwareDataSource(pool, this::borrowed);
    }

    /** The data source to give every adapter: it knows the transaction open on this thread. */
    public DataSource dataSource() {
        return transactionAware;
    }

    @Override
    public <T> T inTransaction(Supplier<T> work) {
        return open(work, false);
    }

    @Override
    public <T> T inReadOnlyTransaction(Supplier<T> work) {
        return open(work, true);
    }

    private <T> T open(Supplier<T> work, boolean readOnly) {
        if (open.get() != null) {
            return work.get();
        }
        Connection connection = begin(readOnly);
        open.set(connection);
        try {
            T answer;
            try {
                answer = work.get();
            } catch (RuntimeException | Error failure) {
                rollBack(connection, failure);
                throw translated(failure);
            }
            commit(connection);
            return answer;
        } finally {
            open.remove();
            release(connection);
        }
    }

    private Connection begin(boolean readOnly) {
        try {
            Connection connection = pool.getConnection();
            connection.setAutoCommit(false);
            connection.setReadOnly(readOnly);
            return connection;
        } catch (SQLException cannotBegin) {
            throw new TransactionFailed("could not begin a transaction", cannotBegin);
        }
    }

    private static void commit(Connection connection) {
        try {
            connection.commit();
        } catch (SQLException cannotCommit) {
            rollBack(connection, cannotCommit);
            if (LOST_RACE.contains(cannotCommit.getSQLState())) {
                throw new VersionConflict(cannotCommit.getMessage(), cannotCommit);
            }
            throw new TransactionFailed("could not commit the transaction", cannotCommit);
        }
    }

    private static void rollBack(Connection connection, Throwable why) {
        try {
            connection.rollback();
        } catch (SQLException cannotRollBack) {
            why.addSuppressed(cannotRollBack);
        }
    }

    /** The connection goes back to the pool as the pool lent it: committing on its own, writable. */
    private static void release(Connection connection) {
        try (connection) {
            connection.setAutoCommit(true);
            connection.setReadOnly(false);
        } catch (SQLException cannotRelease) {
            // the transaction is already over; a connection that cannot be reset is the pool's to evict
        }
    }

    /** A race lost anywhere in the failure's causes is the runner's to retry; anything else goes on as it was. */
    private static RuntimeException translated(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql && LOST_RACE.contains(sql.getSQLState())) {
                return new VersionConflict(sql.getMessage(), failure);
            }
        }
        if (failure instanceof Error error) {
            throw error;
        }
        return (RuntimeException) failure;
    }

    /** The open transaction's connection, as an adapter may hold it; null outside a transaction. */
    private Connection borrowed() {
        Connection connection = open.get();
        if (connection == null) {
            return null;
        }
        return (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(),
                new Class<?>[] {Connection.class},
                (proxy, method, arguments) -> {
                    if (method.getName().equals("close")) {
                        return null;
                    }
                    if (OWNERS_ONLY.contains(method.getName())) {
                        throw new IllegalStateException(method.getName()
                                + " inside a scenario's transaction: the runner ends it, not an adapter");
                    }
                    try {
                        return method.invoke(connection, arguments);
                    } catch (InvocationTargetException thrown) {
                        throw thrown.getCause();
                    }
                });
    }
}
