package com.jrobertgardzinski.orchestration.micronaut;

import com.jrobertgardzinski.orchestration.transaction.VersionConflict;
import io.micronaut.context.ApplicationContext;
import io.micronaut.core.type.Argument;
import io.micronaut.data.exceptions.OptimisticLockException;
import io.micronaut.transaction.TransactionOperations;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The port's contract, held by Micronaut's REAL JDBC transaction manager over a real H2. */
class MicronautTransactionsTest {

    private ApplicationContext context;
    private TransactionOperations<Connection> operations;
    private MicronautTransactions transactions;

    @BeforeEach
    void database() {
        context = ApplicationContext.run(Map.of(
                "datasources.default.url", "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1",
                "datasources.default.driver-class-name", "org.h2.Driver",
                "datasources.default.username", "sa",
                "datasources.default.password", ""));
        operations = context.getBean(Argument.of(TransactionOperations.class, Connection.class));
        transactions = new MicronautTransactions(operations);
        operations.executeWrite(status -> sql("create table memes (id varchar(64) primary key)"));
    }

    @AfterEach
    void close() {
        context.close();
    }

    @Test
    @DisplayName("the work's writes commit together")
    void writes_commit_together() {
        transactions.inTransaction(() -> {
            insert("meme-1");
            insert("meme-2");
            return null;
        });

        assertThat(count()).isEqualTo(2);
    }

    @Test
    @DisplayName("a failure takes every write back, and the exception goes on unchanged")
    void a_failure_takes_every_write_back() {
        IllegalStateException failure = new IllegalStateException("tags could not be saved");

        assertThatThrownBy(() -> transactions.inTransaction(() -> {
            insert("meme-1");
            throw failure;
        })).isSameAs(failure);

        assertThat(count()).isZero();
    }

    @Test
    @DisplayName("a nested call joins the open transaction: the outer failure takes the inner write back too")
    void a_nested_call_joins() {
        assertThatThrownBy(() -> transactions.inTransaction(() -> {
            transactions.inTransaction(() -> insert("meme-inner"));
            insert("meme-outer");
            throw new IllegalStateException("outer failed");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(count()).isZero();
    }

    @Test
    @DisplayName("the read-only door opens a read-only transaction")
    void read_only_is_read_only() {
        boolean readOnly = transactions.inReadOnlyTransaction(this::currentIsReadOnly);
        boolean readWrite = transactions.inTransaction(this::currentIsReadOnly);

        assertThat(readOnly).isTrue();
        assertThat(readWrite).isFalse();
    }

    @Test
    @DisplayName("Micronaut Data's optimistic-lock failure leaves as VersionConflict, the original as its cause")
    void a_lost_race_is_a_version_conflict() {
        OptimisticLockException stale = new OptimisticLockException("meme-1 changed");

        assertThatThrownBy(() -> transactions.inTransaction(() -> {
            throw stale;
        }))
                .isInstanceOf(VersionConflict.class)
                .hasCause(stale);
    }

    private boolean currentIsReadOnly() {
        return operations.findTransactionStatus()
                .orElseThrow()
                .getTransactionDefinition()
                .isReadOnly()
                .orElse(false);
    }

    private int insert(String id) {
        return sql("insert into memes (id) values ('" + id + "')");
    }

    private int sql(String statement) {
        try (Statement sql = operations.getConnection().createStatement()) {
            return sql.executeUpdate(statement);
        } catch (SQLException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private int count() {
        return operations.executeRead(status -> {
            try (Statement sql = status.getConnection().createStatement();
                 ResultSet rows = sql.executeQuery("select count(*) from memes")) {
                rows.next();
                return rows.getInt(1);
            }
        });
    }
}
