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

/**
 * The step-up twin of {@link PendingAuthenticationJdbcRepository}: each query here is there for the
 * reason its counterpart gives.
 */
@JdbcRepository(dialect = Dialect.POSTGRES)
@Requires(beans = DataSource.class)
interface StepUpTicketJdbcRepository extends CrudRepository<StepUpTicketEntity, String> {

    @Query("SELECT * FROM step_up_tickets WHERE ticket_hash = :ticketHash AND expires_at >= :now")
    Optional<StepUpTicketEntity> findLive(String ticketHash, LocalDateTime now);

    @Query("SELECT * FROM step_up_tickets WHERE ticket_hash = :ticketHash AND expires_at >= :now FOR UPDATE")
    Optional<StepUpTicketEntity> lockLive(String ticketHash, LocalDateTime now);

    @Query("INSERT INTO step_up_tickets (ticket_hash, email, access_token, action, chain_email, source_ip,"
            + " source_user_agent, factor_types, challenge_code_hash, challenge_expires_at,"
            + " challenge_public_data, attempts_left, expires_at)"
            + " VALUES (:ticketHash, :email, :accessToken, :action, :chainEmail, :sourceIp, :sourceUserAgent,"
            + " :factorTypes, :challengeCodeHash, :challengeExpiresAt, :challengePublicData, :attemptsLeft,"
            + " :expiresAt)"
            + " ON CONFLICT (ticket_hash) DO UPDATE SET email = EXCLUDED.email,"
            + " access_token = EXCLUDED.access_token, action = EXCLUDED.action,"
            + " chain_email = EXCLUDED.chain_email, source_ip = EXCLUDED.source_ip,"
            + " source_user_agent = EXCLUDED.source_user_agent, factor_types = EXCLUDED.factor_types,"
            + " challenge_code_hash = EXCLUDED.challenge_code_hash,"
            + " challenge_expires_at = EXCLUDED.challenge_expires_at,"
            + " challenge_public_data = EXCLUDED.challenge_public_data,"
            + " attempts_left = EXCLUDED.attempts_left, expires_at = EXCLUDED.expires_at")
    void put(String ticketHash, String email, String accessToken, String action, String chainEmail,
             @Nullable String sourceIp, @Nullable String sourceUserAgent, String[] factorTypes,
             @Nullable String challengeCodeHash, @Nullable LocalDateTime challengeExpiresAt,
             @Nullable String challengePublicData, int attemptsLeft, LocalDateTime expiresAt);

    /** Retention on the back of a write, as for sign-ins; this row also holds a session's token. */
    @Query("DELETE FROM step_up_tickets WHERE expires_at < :now AND ticket_hash IN"
            + " (SELECT ticket_hash FROM step_up_tickets WHERE expires_at < :now"
            + " LIMIT 100 FOR UPDATE SKIP LOCKED)")
    int deleteExpired(LocalDateTime now);
}
