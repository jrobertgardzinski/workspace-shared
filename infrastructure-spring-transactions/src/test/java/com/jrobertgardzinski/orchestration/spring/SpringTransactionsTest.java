package com.jrobertgardzinski.orchestration.spring;

import com.jrobertgardzinski.orchestration.transaction.VersionConflict;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The port's contract, held by a REAL Spring transaction manager over a real H2. */
class SpringTransactionsTest {

    private JdbcTemplate jdbc;
    private SpringTransactions transactions;

    @BeforeEach
    void database() {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("create table memes (id varchar(64) primary key)");
        transactions = new SpringTransactions(new DataSourceTransactionManager(dataSource));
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
        boolean readOnly = transactions.inReadOnlyTransaction(
                TransactionSynchronizationManager::isCurrentTransactionReadOnly);
        boolean readWrite = transactions.inTransaction(
                TransactionSynchronizationManager::isCurrentTransactionReadOnly);

        assertThat(readOnly).isTrue();
        assertThat(readWrite).isFalse();
    }

    @Test
    @DisplayName("Spring's optimistic-locking failure leaves as VersionConflict, the original as its cause")
    void a_lost_race_is_a_version_conflict() {
        OptimisticLockingFailureException stale = new OptimisticLockingFailureException("meme-1 changed");

        assertThatThrownBy(() -> transactions.inTransaction(() -> {
            throw stale;
        }))
                .isInstanceOf(VersionConflict.class)
                .hasCause(stale);
    }

    private int insert(String id) {
        return jdbc.update("insert into memes (id) values (?)", id);
    }

    private int count() {
        return jdbc.queryForObject("select count(*) from memes", Integer.class);
    }
}
