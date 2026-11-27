package com.jrobertgardzinski.persistence;

import com.jrobertgardzinski.TotpSecretCipher;
import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.security.domain.vo.FactorType;
import com.jrobertgardzinski.security.usecase.mfa.Challenge;
import com.jrobertgardzinski.security.usecase.mfa.EnrolmentChallengeRepository;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.annotation.Value;
import jakarta.inject.Singleton;

import javax.sql.DataSource;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Optional;

/**
 * Postgres-backed {@link EnrolmentChallengeRepository} (V3): half-finished enrolments as rows, so
 * a scenario that starts or spends one commits or rolls back with it.
 *
 * <p>Memory could not: {@code EnrolFactor} spends the caller's one-shot elevation and writes the
 * pending enrolment in one transaction, and with both in memory a failure after them took back
 * neither — the elevation stayed spent for an enrolment the transaction said never started.
 *
 * <p><b>A pending TOTP enrolment holds the seed itself</b>, and there is no enrolled row yet to
 * point at, so this table cannot keep a reference the way the ticket tables do. It keeps what
 * {@code enrolled_factors} keeps instead: the seed as AES-GCM ciphertext ({@link TotpSecretCipher},
 * under the same rule — {@link JdbcEnrolledFactorRepository#isASecret}), an address as it is. A seed
 * the key can no longer open is as good as absent; the person starts the enrolment again.
 *
 * <p>The deadline is the in-memory store's: the challenge's own expiry, or the store's window for a
 * factor that has none (TOTP), recomputed on every write. It is enforced on read here — the twin
 * waits for its sweeper — and expired rows go on the back of the next write.
 */
@Singleton
@Requires(beans = DataSource.class)
final class JdbcEnrolmentChallengeRepository implements EnrolmentChallengeRepository {

    private final EnrolmentChallengeJdbcRepository repository;
    private final TotpSecretCipher cipher;
    private final Clock clock;
    private final int ttlMinutes;

    JdbcEnrolmentChallengeRepository(EnrolmentChallengeJdbcRepository repository,
                                     TotpSecretCipher cipher,
                                     Clock clock,
                                     @Value("${security.mfa.enrolment.ttl-minutes:15}") int ttlMinutes) {
        this.repository = repository;
        this.cipher = cipher;
        this.clock = clock;
        this.ttlMinutes = ttlMinutes;
    }

    @Override
    public void put(Email user, FactorType type, PendingEnrolment enrolment) {
        LocalDateTime now = LocalDateTime.now(clock);
        Challenge challenge = enrolment.challenge();
        repository.put(
                EnrolledFactorEntity.keyOf(user.value(), type.value()),
                user.value(),
                type.value(),
                stored(type, enrolment.secretMaterial()),
                challenge == null ? null : challenge.codeHash(),
                challenge == null ? null : challenge.expiresAt(),
                challenge == null ? null : challenge.publicData(),
                enrolment.attemptsLeft(),
                challenge != null ? challenge.expiresAt() : now.plusMinutes(ttlMinutes));
        repository.deleteExpired(now);
    }

    @Override
    public Optional<PendingEnrolment> get(Email user, FactorType type) {
        return repository.findLive(EnrolledFactorEntity.keyOf(user.value(), type.value()), LocalDateTime.now(clock))
                .flatMap(this::enrolmentOf);
    }

    @Override
    public void remove(Email user, FactorType type) {
        repository.deleteById(EnrolledFactorEntity.keyOf(user.value(), type.value()));
    }

    private String stored(FactorType type, String secretMaterial) {
        return secretMaterial != null && JdbcEnrolledFactorRepository.isASecret(type.value())
                ? cipher.encrypt(secretMaterial) : secretMaterial;
    }

    private Optional<PendingEnrolment> enrolmentOf(EnrolmentChallengeEntity row) {
        String secretMaterial;
        try {
            secretMaterial = JdbcEnrolledFactorRepository.isASecret(row.factorType())
                    ? cipher.decrypt(row.secretMaterial()) : row.secretMaterial();
        } catch (IllegalStateException keyChanged) {
            return Optional.empty();
        }
        Challenge challenge = row.challengeCodeHash() == null && row.challengeExpiresAt() == null
                && row.challengePublicData() == null
                ? null
                : new Challenge(row.challengeCodeHash(), row.challengeExpiresAt(), row.challengePublicData());
        return Optional.of(new PendingEnrolment(secretMaterial, challenge, row.attemptsLeft()));
    }
}
