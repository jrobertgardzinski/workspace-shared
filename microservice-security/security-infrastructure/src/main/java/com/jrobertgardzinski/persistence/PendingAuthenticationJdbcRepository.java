package com.jrobertgardzinski.persistence;

import io.micronaut.context.annotation.Requires;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.data.annotation.Query;
import io.micronaut.data.jdbc.annotation.JdbcRepository;
import io.micronaut.data.model.query.builder.sql.Dialect;
import io.micronaut.data.repository.CrudRepository;

import javax.sql.DataSource;
import java.time.LocalDateTime;
import java.util.Optional;

@JdbcRepository(dialect = Dialect.POSTGRES)
@Requires(beans = DataSource.class)
interface PendingAuthenticationJdbcRepository extends CrudRepository<PendingAuthenticationEntity, String> {

    /** A chain past its window is as good as absent — decided here, not by a sweeper's timing. */
    @Query("SELECT * FROM pending_authentications WHERE ticket_hash = :ticketHash AND expires_at >= :now")
    Optional<PendingAuthenticationEntity> findLive(String ticketHash, LocalDateTime now);

    /**
     * The same row, locked until the caller's transaction ends: the first half of a read-change-
     * write that two proofs in flight must not interleave (see the port's {@code update}).
     */
    @Query("SELECT * FROM pending_authentications WHERE ticket_hash = :ticketHash AND expires_at >= :now"
            + " FOR UPDATE")
    Optional<PendingAuthenticationEntity> lockLive(String ticketHash, LocalDateTime now);

    /**
     * Write the chain under this ticket, whether or not a row is there: what the in-memory store's
     * {@code put} did, in one statement, so two writers of the same ticket meet on the primary key
     * instead of in a unique violation.
     */
    @Query("INSERT INTO pending_authentications (ticket_hash, email, source_ip, source_user_agent,"
            + " factor_types, challenge_code_hash, challenge_expires_at, challenge_public_data,"
            + " attempts_left, expires_at)"
            + " VALUES (:ticketHash, :email, :sourceIp, :sourceUserAgent, :factorTypes, :challengeCodeHash,"
            + " :challengeExpiresAt, :challengePublicData, :attemptsLeft, :expiresAt)"
            + " ON CONFLICT (ticket_hash) DO UPDATE SET email = EXCLUDED.email,"
            + " source_ip = EXCLUDED.source_ip, source_user_agent = EXCLUDED.source_user_agent,"
            + " factor_types = EXCLUDED.factor_types, challenge_code_hash = EXCLUDED.challenge_code_hash,"
            + " challenge_expires_at = EXCLUDED.challenge_expires_at,"
            + " challenge_public_data = EXCLUDED.challenge_public_data,"
            + " attempts_left = EXCLUDED.attempts_left, expires_at = EXCLUDED.expires_at")
    void put(String ticketHash, String email, @Nullable String sourceIp, @Nullable String sourceUserAgent,
             String[] factorTypes, @Nullable String challengeCodeHash, @Nullable LocalDateTime challengeExpiresAt,
             @Nullable String challengePublicData, int attemptsLeft, LocalDateTime expiresAt);

    /**
     * Retention, a batch at a time, on the back of a write: a sign-in abandoned after the password
     * step left its row for good otherwise, with an address and a source in it. {@code SKIP LOCKED}
     * because this runs inside somebody's sign-in and must never wait on another one's ticket.
     */
    @Query("DELETE FROM pending_authentications WHERE expires_at < :now AND ticket_hash IN"
            + " (SELECT ticket_hash FROM pending_authentications WHERE expires_at < :now"
            + " LIMIT 100 FOR UPDATE SKIP LOCKED)")
    int deleteExpired(LocalDateTime now);
}
