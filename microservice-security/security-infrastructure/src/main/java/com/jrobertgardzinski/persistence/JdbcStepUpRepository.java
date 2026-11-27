package com.jrobertgardzinski.persistence;

import com.jrobertgardzinski.TokenHashing;
import com.jrobertgardzinski.TotpSecretCipher;
import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.security.domain.repository.EnrolledFactorRepository;
import com.jrobertgardzinski.security.domain.vo.StepUpAction;
import com.jrobertgardzinski.security.usecase.mfa.StepUpRepository;
import io.micronaut.context.annotation.Requires;
import io.micronaut.transaction.TransactionOperations;
import jakarta.inject.Singleton;

import javax.sql.DataSource;
import java.security.SecureRandom;
import java.sql.Connection;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.Optional;
import java.util.function.UnaryOperator;

/**
 * Postgres-backed {@link StepUpRepository} (V3) — the sign-in store's twin, for the same reason:
 * a step-up's chain is spent and advanced inside the scenario's transaction, and only a row goes
 * back when that transaction does.
 *
 * <p><b>The access token is ciphertext.</b> A step-up remembers which session to elevate once the
 * chain completes, and {@code ContinueStepUp} elevates exactly the token it is handed back, so a
 * one-way digest (what {@code sessions} and {@code session_elevations} keep) cannot serve here:
 * the token has to come back out. It is encrypted with {@link TotpSecretCipher} — AES-GCM under
 * {@code security.mfa.secret-key}, the key that already protects the seeds — so a copy of the table
 * holds no session anybody can present. A row the key can no longer open (the key was rotated while
 * a step-up was in flight) is as good as absent: the person steps up again, which is what a lost
 * ticket has always cost. The column exists at all only because the port's record carries the raw
 * token; {@code microservice-security/todo.md} has the change to the port that would let it go.
 *
 * <p>The ticket is stored as its SHA-256 and the chain's factors as references, as for sign-ins
 * ({@link FactorChainRows}).
 */
@Singleton
@Requires(beans = DataSource.class)
final class JdbcStepUpRepository implements StepUpRepository {

    private static final SecureRandom RANDOM = new SecureRandom();

    private final StepUpTicketJdbcRepository repository;
    private final FactorChainRows chains;
    private final TotpSecretCipher cipher;
    private final TransactionOperations<Connection> transactions;
    private final Clock clock;

    JdbcStepUpRepository(StepUpTicketJdbcRepository repository,
                         EnrolledFactorRepository factors,
                         TotpSecretCipher cipher,
                         TransactionOperations<Connection> transactions,
                         Clock clock) {
        this.repository = repository;
        this.chains = new FactorChainRows(factors);
        this.cipher = cipher;
        this.transactions = transactions;
        this.clock = clock;
    }

    @Override
    public String open(StepUpPending pending) {
        String ticket = randomTicket();
        repository.save(rowOf(TokenHashing.hash(ticket), pending));
        repository.deleteExpired(LocalDateTime.now(clock));
        return ticket;
    }

    @Override
    public Optional<StepUpPending> find(String ticket) {
        return repository.findLive(TokenHashing.hash(ticket), LocalDateTime.now(clock))
                .flatMap(this::pendingOf);
    }

    @Override
    public void replace(String ticket, StepUpPending pending) {
        StepUpTicketEntity row = rowOf(TokenHashing.hash(ticket), pending);
        repository.put(row.ticketHash(), row.email(), row.accessToken(), row.action(), row.chainEmail(),
                row.sourceIp(), row.sourceUserAgent(), row.factorTypes(), row.challengeCodeHash(),
                row.challengeExpiresAt(), row.challengePublicData(), row.attemptsLeft(), row.expiresAt());
    }

    /**
     * One step under a row lock, as {@link JdbcPendingAuthenticationRepository#update} — and it
     * matters as much here: {@link #chains()} spends a step-up's attempts through this method, so
     * the port's default (find, then replace) would let concurrent proofs share one attempt.
     */
    @Override
    public Optional<StepUpPending> update(String ticket, UnaryOperator<StepUpPending> change) {
        String ticketHash = TokenHashing.hash(ticket);
        return transactions.executeWrite(status -> {
            Optional<StepUpPending> current = repository.lockLive(ticketHash, LocalDateTime.now(clock))
                    .flatMap(this::pendingOf);
            if (current.isEmpty()) {
                return Optional.empty();
            }
            StepUpPending next = change.apply(current.get());
            repository.update(rowOf(ticketHash, next));
            return Optional.of(next);
        });
    }

    @Override
    public void close(String ticket) {
        repository.deleteById(TokenHashing.hash(ticket));
    }

    private StepUpTicketEntity rowOf(String ticketHash, StepUpPending pending) {
        return StepUpTicketEntity.of(ticketHash, pending.email().value(), cipher.encrypt(pending.accessToken()),
                pending.action().wire(), FactorChainRows.columnsOf(pending.chain()));
    }

    private Optional<StepUpPending> pendingOf(StepUpTicketEntity row) {
        String accessToken;
        try {
            accessToken = cipher.decrypt(row.accessToken());
        } catch (IllegalStateException keyChanged) {
            return Optional.empty();
        }
        return chains.chainOf(row.chain())
                .map(chain -> new StepUpPending(Email.of(row.email()), accessToken,
                        StepUpAction.of(row.action()), chain));
    }

    private static String randomTicket() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
