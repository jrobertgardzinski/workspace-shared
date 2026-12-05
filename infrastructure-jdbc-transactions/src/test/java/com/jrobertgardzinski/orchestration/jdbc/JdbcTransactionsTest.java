package com.jrobertgardzinski.orchestration.jdbc;

import com.jrobertgardzinski.orchestration.transaction.VersionConflict;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The port's contract over a real H2, with an adapter written the way plain-JDBC adapters are:
 * get a connection from the data source, run a statement, close it.
 */
class JdbcTransactionsTest {

    private JdbcTransactions transactions;
    private DataSource adapters;

    @BeforeEach
    void database() throws SQLException {
        JdbcDataSource pool = new JdbcDataSource();
        pool.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        pool.setUser("sa");
        transactions = new JdbcTransactions(rememberingReadOnly(pool));
        adapters = transactions.dataSource();
        try (Connection connection = pool.getConnection()) {
            connection.createStatement().execute("create table sagas (id varchar(64) primary key)");
        }
    }

    @Test
    @DisplayName("the work's writes commit together")
    void writes_commit_together() {
        transactions.inTransaction(() -> {
            insert("saga-1");
            insert("saga-2");
            return null;
        });

        assertThat(count()).isEqualTo(2);
    }

    @Test
    @DisplayName("a failure takes every write back, and the exception goes on unchanged")
    void a_failure_takes_every_write_back() {
        IllegalStateException failure = new IllegalStateException("the participant list is empty");

        assertThatThrownBy(() -> transactions.inTransaction(() -> {
            insert("saga-1");
            throw failure;
        })).isSameAs(failure);
        assertThat(count()).isZero();
    }

    @Test
    @DisplayName("a nested call joins the open transaction: the outer failure takes the inner write back too")
    void a_nested_call_joins() {
        assertThatThrownBy(() -> transactions.inTransaction(() -> {
            transactions.inTransaction(() -> insert("saga-inner"));
            insert("saga-outer");
            throw new IllegalStateException("outer failed");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(count()).isZero();
    }

    @Test
    @DisplayName("inside a transaction every adapter gets the same connection, and its close ends nothing")
    void adapters_share_the_open_transaction() {
        transactions.inTransaction(() -> {
            insert("saga-1");
            assertThat(countThroughAdapters()).isEqualTo(1);
            return null;
        });

        assertThat(count()).isEqualTo(1);
    }

    @Test
    @DisplayName("outside a transaction an adapter's statement commits alone")
    void outside_a_transaction_a_statement_commits_alone() {
        insert("saga-1");

        assertThat(count()).isEqualTo(1);
    }

    @Test
    @DisplayName("an adapter may not end the scenario's transaction itself")
    void an_adapter_may_not_commit() {
        assertThatThrownBy(() -> transactions.inTransaction(() -> {
            try (Connection connection = adapters.getConnection()) {
                connection.commit();
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
            return null;
        })).isInstanceOf(IllegalStateException.class).hasMessageContaining("the runner ends it");
    }

    @Test
    @DisplayName("the read-only door tells the driver the transaction is read-only (Postgres then refuses writes)")
    void read_only_is_read_only() {
        boolean readOnly = transactions.inReadOnlyTransaction(this::currentIsReadOnly);
        boolean readWrite = transactions.inTransaction(this::currentIsReadOnly);

        assertThat(readOnly).isTrue();
        assertThat(readWrite).isFalse();
    }

    @Test
    @DisplayName("a race lost to another transaction leaves as VersionConflict, after the rollback")
    void a_lost_race_is_a_version_conflict() {
        assertThatThrownBy(() -> transactions.inTransaction(() -> {
            insert("saga-1");
            throw new IllegalStateException("the update failed",
                    new SQLException("could not serialize access", "40001"));
        })).isInstanceOf(VersionConflict.class);

        assertThat(count()).isZero();
    }

    private Void insert(String id) {
        try (Connection connection = adapters.getConnection();
             PreparedStatement insert = connection.prepareStatement("insert into sagas (id) values (?)")) {
            insert.setString(1, id);
            insert.executeUpdate();
            return null;
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private int countThroughAdapters() {
        try (Connection connection = adapters.getConnection();
             ResultSet rows = connection.createStatement().executeQuery("select count(*) from sagas")) {
            rows.next();
            return rows.getInt(1);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Counted outside any transaction, so only what was committed shows. */
    private int count() {
        return countThroughAdapters();
    }

    private boolean currentIsReadOnly() {
        try (Connection connection = adapters.getConnection()) {
            return connection.isReadOnly();
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * H2 ignores {@code setReadOnly} and always answers {@code isReadOnly()} with false; Postgres
     * holds it. So the pool here remembers what each connection was told, which is the engine's
     * whole part in the promise.
     */
    private static DataSource rememberingReadOnly(DataSource pool) {
        return (DataSource) Proxy.newProxyInstance(DataSource.class.getClassLoader(), new Class<?>[] {DataSource.class},
                (proxy, method, arguments) -> {
                    Object answer = invoke(pool, method, arguments);
                    if (!method.getName().equals("getConnection")) {
                        return answer;
                    }
                    Connection connection = (Connection) answer;
                    boolean[] readOnly = {false};
                    return Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[] {Connection.class},
                            (inner, call, values) -> switch (call.getName()) {
                                case "setReadOnly" -> {
                                    readOnly[0] = (Boolean) values[0];
                                    yield invoke(connection, call, values);
                                }
                                case "isReadOnly" -> readOnly[0];
                                default -> invoke(connection, call, values);
                            });
                });
    }

    private static Object invoke(Object target, java.lang.reflect.Method method, Object[] arguments) throws Throwable {
        try {
            return method.invoke(target, arguments);
        } catch (InvocationTargetException thrown) {
            throw thrown.getCause();
        }
    }
}
