package com.jrobertgardzinski.persistence;

import io.micronaut.context.annotation.Requires;
import io.micronaut.data.annotation.Query;
import io.micronaut.data.jdbc.annotation.JdbcRepository;
import io.micronaut.data.model.query.builder.sql.Dialect;
import io.micronaut.data.repository.GenericRepository;

import javax.sql.DataSource;

@JdbcRepository(dialect = Dialect.POSTGRES)
@Requires(beans = DataSource.class)
interface SpentTotpStepJdbcRepository extends GenericRepository<SpentTotpStepEntity, String> {

    /**
     * Raise the factor's highest spent step to this one if it is higher, and say whether it was —
     * ONE statement.
     *
     * <p>Reading the highest step and writing the new one after would let two relays of the same
     * code both read "not spent yet" and both sign in, which is the replay this table exists to
     * stop. Here the primary key decides: the first claim inserts or raises the row; a second
     * claim of the same step blocks on that row, and once the first commits its {@code WHERE}
     * finds the stored step no longer lower, changes nothing and loses. If the first rolls back,
     * the step was never spent and the second may have it.
     *
     * @return 1 if the step was higher than anything spent (it is spent now), 0 otherwise
     */
    @Query("INSERT INTO spent_totp_steps (factor_id, highest_step) VALUES (:factorId, :step)"
            + " ON CONFLICT (factor_id) DO UPDATE SET highest_step = EXCLUDED.highest_step"
            + " WHERE spent_totp_steps.highest_step < EXCLUDED.highest_step")
    int raise(String factorId, long step);

    /**
     * Retention on the back of a write: a step an hour old cannot be replayed (the factor looks
     * one step either side of now), and the row names an account. {@code SKIP LOCKED}: never wait
     * on somebody else's sign-in.
     */
    @Query("DELETE FROM spent_totp_steps WHERE highest_step < :oldest AND factor_id IN"
            + " (SELECT factor_id FROM spent_totp_steps WHERE highest_step < :oldest"
            + " LIMIT 100 FOR UPDATE SKIP LOCKED)")
    int deleteOlderThan(long oldest);
}
