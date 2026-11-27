package com.jrobertgardzinski.persistence;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.security.domain.entity.EnrolledFactor;
import com.jrobertgardzinski.security.domain.repository.EnrolledFactorRepository;
import com.jrobertgardzinski.security.domain.vo.IpAddress;
import com.jrobertgardzinski.security.domain.vo.Source;
import com.jrobertgardzinski.security.usecase.mfa.Challenge;
import com.jrobertgardzinski.security.usecase.mfa.PendingAuthentication;
import io.micronaut.core.annotation.Nullable;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * A factor chain ({@link PendingAuthentication}) as the two ticket tables hold it, and back again —
 * shared by {@link JdbcPendingAuthenticationRepository} and {@link JdbcStepUpRepository}.
 *
 * <p>A chain carries the enrolled factors it still owes, and an {@link EnrolledFactor} carries its
 * material: for TOTP, the seed that mints the codes. {@code enrolled_factors} encrypts that seed at
 * rest; copying the factors into a ticket row would have put the seeds of every sign-in in flight
 * beside it, under a retention of their own. So a row names the factors by what identifies them in
 * {@code enrolled_factors} — the chain's address and each factor's type, in order — and reading the
 * row reads the factors again through {@link EnrolledFactorRepository}, which decrypts.
 *
 * <p>That makes a row depend on the factors it names. When one is gone (removed, reset by an
 * administrator, moved with the account to a new address), the chain can no longer ask for it and
 * the ticket is as good as absent: the person starts over from the password, which is what a lost
 * ticket has always cost. The in-memory copy kept asking for a factor that was no longer enrolled,
 * which was never the better answer. A factor that was re-enrolled is read as it is now.
 */
final class FactorChainRows {

    /** The columns a chain occupies, the same in both ticket tables. */
    record Columns(String email,
                   @Nullable String sourceIp,
                   @Nullable String sourceUserAgent,
                   String[] factorTypes,
                   @Nullable String challengeCodeHash,
                   @Nullable LocalDateTime challengeExpiresAt,
                   @Nullable String challengePublicData,
                   int attemptsLeft,
                   LocalDateTime expiresAt) {
    }

    private final EnrolledFactorRepository factors;

    FactorChainRows(EnrolledFactorRepository factors) {
        this.factors = factors;
    }

    /**
     * The chain as columns: references to its factors, never their material.
     *
     * <p>Every chain is opened over {@code findByUser(email)} for its own address, so a factor of
     * somebody else's is not a chain this service builds. It is refused rather than stored under
     * the chain's address, where reading it back would quietly resolve a different factor.
     */
    static Columns columnsOf(PendingAuthentication chain) {
        for (EnrolledFactor factor : chain.remaining()) {
            if (!factor.userEmail().equals(chain.email())) {
                throw new IllegalArgumentException("a chain walks the factors of its own account,"
                        + " and this one names a factor of another");
            }
        }
        Optional<Challenge> challenge = chain.challenge();
        return new Columns(
                chain.email().value(),
                chain.source().map(source -> source.ipAddress().value()).orElse(null),
                chain.source().map(Source::userAgent).orElse(null),
                chain.remaining().stream().map(factor -> factor.type().value()).toArray(String[]::new),
                challenge.map(Challenge::codeHash).orElse(null),
                challenge.map(Challenge::expiresAt).orElse(null),
                challenge.map(Challenge::publicData).orElse(null),
                chain.attemptsLeft(),
                chain.expiresAt());
    }

    /** The chain again, with its factors read as they are enrolled now; empty if one is gone. */
    Optional<PendingAuthentication> chainOf(Columns columns) {
        Email email = Email.of(columns.email());
        List<EnrolledFactor> enrolled = columns.factorTypes().length == 0 ? List.of() : factors.findByUser(email);
        List<EnrolledFactor> remaining = new ArrayList<>();
        for (String type : columns.factorTypes()) {
            Optional<EnrolledFactor> factor = enrolled.stream()
                    .filter(candidate -> candidate.type().value().equals(type))
                    .findFirst();
            if (factor.isEmpty()) {
                return Optional.empty();
            }
            remaining.add(factor.get());
        }
        Optional<Source> source = columns.sourceIp() == null
                ? Optional.empty()
                : Optional.of(new Source(IpAddress.of(columns.sourceIp()), columns.sourceUserAgent()));
        return Optional.of(new PendingAuthentication(email, source, List.copyOf(remaining),
                challengeOf(columns), columns.attemptsLeft(), columns.expiresAt()));
    }

    /** A possession factor (TOTP) has no challenge at all, and then all three columns are NULL. */
    private static Challenge challengeOf(Columns columns) {
        if (columns.challengeCodeHash() == null && columns.challengeExpiresAt() == null
                && columns.challengePublicData() == null) {
            return null;
        }
        return new Challenge(columns.challengeCodeHash(), columns.challengeExpiresAt(),
                columns.challengePublicData());
    }
}
