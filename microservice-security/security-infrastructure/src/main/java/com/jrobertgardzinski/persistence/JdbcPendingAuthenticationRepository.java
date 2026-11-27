package com.jrobertgardzinski.persistence;

import com.jrobertgardzinski.TokenHashing;
import com.jrobertgardzinski.security.domain.repository.EnrolledFactorRepository;
import com.jrobertgardzinski.security.usecase.mfa.PendingAuthentication;
import com.jrobertgardzinski.security.usecase.mfa.PendingAuthenticationRepository;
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
 * Postgres-backed {@link PendingAuthenticationRepository} (V3): sign-ins in flight as rows of the
 * service's own database, so what a scenario does to one commits or rolls back with the rest of
 * that scenario.
 *
 * <p>It used to be memory alone. Every scenario that touches a ticket runs in one transaction, and
 * a rollback could not take back a write to a map: a proof that advanced the chain to an e-mailed
 * code and then failed left the chain waiting for a code whose outbox row had rolled back, so it
 * was never sent; a scenario run again after a lost race spent its attempt twice. Memory also tied
 * a sign-in to the instance that started it.
 *
 * <p>The ticket is stored as its SHA-256 ({@link TokenHashing}), as session tokens are: together
 * with a factor's proof it is what completes a sign-in. The factors are stored as references and
 * read back through {@link EnrolledFactorRepository} — see {@link FactorChainRows}.
 */
@Singleton
@Requires(beans = DataSource.class)
final class JdbcPendingAuthenticationRepository implements PendingAuthenticationRepository {

    private static final SecureRandom RANDOM = new SecureRandom();

    private final PendingAuthenticationJdbcRepository repository;
    private final FactorChainRows chains;
    private final TransactionOperations<Connection> transactions;
    private final Clock clock;

    JdbcPendingAuthenticationRepository(PendingAuthenticationJdbcRepository repository,
                                        EnrolledFactorRepository factors,
                                        TransactionOperations<Connection> transactions,
                                        Clock clock) {
        this.repository = repository;
        this.chains = new FactorChainRows(factors);
        this.transactions = transactions;
        this.clock = clock;
    }

    @Override
    public String open(PendingAuthentication pending) {
        String ticket = randomTicket();
        repository.save(PendingAuthenticationEntity.of(TokenHashing.hash(ticket),
                FactorChainRows.columnsOf(pending)));
        repository.deleteExpired(LocalDateTime.now(clock));
        return ticket;
    }

    @Override
    public Optional<PendingAuthentication> find(String ticket) {
        return repository.findLive(TokenHashing.hash(ticket), LocalDateTime.now(clock))
                .flatMap(row -> chains.chainOf(row.chain()));
    }

    @Override
    public void replace(String ticket, PendingAuthentication pending) {
        FactorChainRows.Columns chain = FactorChainRows.columnsOf(pending);
        repository.put(TokenHashing.hash(ticket), chain.email(), chain.sourceIp(), chain.sourceUserAgent(),
                chain.factorTypes(), chain.challengeCodeHash(), chain.challengeExpiresAt(),
                chain.challengePublicData(), chain.attemptsLeft(), chain.expiresAt());
    }

    /**
     * Read, change and write back under a row lock, in the caller's transaction or in one of its
     * own when there is none — so it is one step whoever calls it.
     *
     * <p>The in-memory store made this one step with {@code ConcurrentHashMap.computeIfPresent},
     * which holds the bin's lock across the function. The lock here is the row's: a second proof
     * for the same ticket waits on {@code FOR UPDATE} until the first one's transaction ends and
     * then reads what it wrote, so twenty proofs presented at once spend twenty attempts rather
     * than the same one twenty times. That cap is the whole protection a second factor adds to a
     * password somebody already has.
     */
    @Override
    public Optional<PendingAuthentication> update(String ticket, UnaryOperator<PendingAuthentication> change) {
        String ticketHash = TokenHashing.hash(ticket);
        return transactions.executeWrite(status -> {
            Optional<PendingAuthentication> current = repository.lockLive(ticketHash, LocalDateTime.now(clock))
                    .flatMap(row -> chains.chainOf(row.chain()));
            if (current.isEmpty()) {
                return Optional.empty();
            }
            PendingAuthentication next = change.apply(current.get());
            repository.update(PendingAuthenticationEntity.of(ticketHash, FactorChainRows.columnsOf(next)));
            return Optional.of(next);
        });
    }

    @Override
    public void close(String ticket) {
        repository.deleteById(TokenHashing.hash(ticket));
    }

    private static String randomTicket() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
