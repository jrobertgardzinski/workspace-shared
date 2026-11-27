package com.jrobertgardzinski.persistence;

import io.micronaut.context.annotation.Requires;
import io.micronaut.data.annotation.Query;
import io.micronaut.data.jdbc.annotation.JdbcRepository;
import io.micronaut.data.model.query.builder.sql.Dialect;
import io.micronaut.data.repository.GenericRepository;

import javax.sql.DataSource;
import java.time.LocalDateTime;

@JdbcRepository(dialect = Dialect.POSTGRES)
@Requires(beans = DataSource.class)
interface SessionElevationJdbcRepository extends GenericRepository<SessionElevationEntity, String> {

    /** Mint, or mint again: a second step-up for the same action starts the window afresh. */
    @Query("INSERT INTO session_elevations (id, elevated_until) VALUES (:id, :until)"
            + " ON CONFLICT (id) DO UPDATE SET elevated_until = EXCLUDED.elevated_until")
    void elevate(String id, LocalDateTime until);

    /**
     * Spend the elevation, and say whether there was a live one to spend — ONE statement.
     *
     * <p>Reading the row and deleting it after would let two requests on one elevation both read
     * it and both pass, which is exactly what one-shot forbids: one re-proof, one sensitive action.
     * A single DELETE is decided by the row lock instead. The second request blocks on the row the
     * first one deleted; if that transaction commits, the second deletes nothing and is refused,
     * and if it rolls back — the change the elevation guarded never happened — the row is back
     * and the second request may spend it.
     *
     * @return 1 if a live elevation was spent, 0 if there was none (or only an expired one)
     */
    @Query("DELETE FROM session_elevations WHERE id = :id AND elevated_until > :now")
    int consumeLive(String id, LocalDateTime now);

    /**
     * Retention on the back of a write: an elevation nobody spends is still a row keyed by a live
     * session's token. {@code SKIP LOCKED}: never wait on somebody else's elevation.
     */
    @Query("DELETE FROM session_elevations WHERE elevated_until <= :now AND id IN"
            + " (SELECT id FROM session_elevations WHERE elevated_until <= :now LIMIT 100 FOR UPDATE SKIP LOCKED)")
    int deleteExpired(LocalDateTime now);
}
