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
interface EnrolmentChallengeJdbcRepository extends CrudRepository<EnrolmentChallengeEntity, String> {

    /**
     * Past its deadline an enrolment is as good as absent: a seed that never expires stays
     * confirmable for ever.
     */
    @Query("SELECT * FROM enrolment_challenges WHERE id = :id AND deadline >= :now")
    Optional<EnrolmentChallengeEntity> findLive(String id, LocalDateTime now);

    /**
     * Start or overwrite the enrolment of this factor type, in one statement: starting the same
     * enrolment twice at once (a double click) meets on the primary key rather than in a unique
     * violation, which delete-then-insert would end in.
     */
    @Query("INSERT INTO enrolment_challenges (id, user_email, factor_type, secret_material,"
            + " challenge_code_hash, challenge_expires_at, challenge_public_data, attempts_left, deadline)"
            + " VALUES (:id, :userEmail, :factorType, :secretMaterial, :challengeCodeHash,"
            + " :challengeExpiresAt, :challengePublicData, :attemptsLeft, :deadline)"
            + " ON CONFLICT (id) DO UPDATE SET user_email = EXCLUDED.user_email,"
            + " factor_type = EXCLUDED.factor_type, secret_material = EXCLUDED.secret_material,"
            + " challenge_code_hash = EXCLUDED.challenge_code_hash,"
            + " challenge_expires_at = EXCLUDED.challenge_expires_at,"
            + " challenge_public_data = EXCLUDED.challenge_public_data,"
            + " attempts_left = EXCLUDED.attempts_left, deadline = EXCLUDED.deadline")
    void put(String id, String userEmail, String factorType, @Nullable String secretMaterial,
             @Nullable String challengeCodeHash, @Nullable LocalDateTime challengeExpiresAt,
             @Nullable String challengePublicData, int attemptsLeft, LocalDateTime deadline);

    /**
     * Retention on the back of a write: starting an enrolment nobody finishes costs one request, so
     * without this the table grew at whatever pace a caller chose — the shape P18 poz. 17 found in
     * the OAuth flow store. {@code SKIP LOCKED}: never wait on somebody else's enrolment.
     */
    @Query("DELETE FROM enrolment_challenges WHERE deadline < :now AND id IN"
            + " (SELECT id FROM enrolment_challenges WHERE deadline < :now LIMIT 100 FOR UPDATE SKIP LOCKED)")
    int deleteExpired(LocalDateTime now);
}
