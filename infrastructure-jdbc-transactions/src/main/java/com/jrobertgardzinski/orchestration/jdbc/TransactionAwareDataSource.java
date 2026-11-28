package com.jrobertgardzinski.orchestration.jdbc;

import javax.sql.DataSource;
import java.io.PrintWriter;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.function.Supplier;
import java.util.logging.Logger;

/**
 * The pool as an adapter sees it: inside a transaction, the transaction's connection; outside one,
 * a connection of the pool's. Made by {@link JdbcTransactions#dataSource()}.
 */
final class TransactionAwareDataSource implements DataSource {

    private final DataSource pool;
    private final Supplier<Connection> borrowed;

    TransactionAwareDataSource(DataSource pool, Supplier<Connection> borrowed) {
        this.pool = pool;
        this.borrowed = borrowed;
    }

    @Override
    public Connection getConnection() throws SQLException {
        Connection inTransaction = borrowed.get();
        return inTransaction != null ? inTransaction : pool.getConnection();
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        Connection inTransaction = borrowed.get();
        return inTransaction != null ? inTransaction : pool.getConnection(username, password);
    }

    @Override
    public PrintWriter getLogWriter() throws SQLException {
        return pool.getLogWriter();
    }

    @Override
    public void setLogWriter(PrintWriter out) throws SQLException {
        pool.setLogWriter(out);
    }

    @Override
    public void setLoginTimeout(int seconds) throws SQLException {
        pool.setLoginTimeout(seconds);
    }

    @Override
    public int getLoginTimeout() throws SQLException {
        return pool.getLoginTimeout();
    }

    @Override
    public Logger getParentLogger() throws SQLFeatureNotSupportedException {
        return pool.getParentLogger();
    }

    @Override
    public <T> T unwrap(Class<T> type) throws SQLException {
        return type.isInstance(this) ? type.cast(this) : pool.unwrap(type);
    }

    @Override
    public boolean isWrapperFor(Class<?> type) throws SQLException {
        return type.isInstance(this) || pool.isWrapperFor(type);
    }
}
