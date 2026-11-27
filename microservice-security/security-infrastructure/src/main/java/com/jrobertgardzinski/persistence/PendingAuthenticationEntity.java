package com.jrobertgardzinski.persistence;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.data.annotation.Id;
import io.micronaut.data.annotation.MappedEntity;
import io.micronaut.data.annotation.TypeDef;
import io.micronaut.data.model.DataType;

import java.time.LocalDateTime;

/**
 * Row of {@code pending_authentications} (V3): a sign-in in flight, addressed by the SHA-256 of its
 * ticket. The factors still owed are named by type ({@link FactorChainRows}), never copied.
 */
@MappedEntity("pending_authentications")
record PendingAuthenticationEntity(
        @Id String ticketHash,
        String email,
        @Nullable String sourceIp,
        @Nullable String sourceUserAgent,
        @TypeDef(type = DataType.STRING_ARRAY) String[] factorTypes,
        @Nullable String challengeCodeHash,
        @Nullable LocalDateTime challengeExpiresAt,
        @Nullable String challengePublicData,
        int attemptsLeft,
        LocalDateTime expiresAt) {

    static PendingAuthenticationEntity of(String ticketHash, FactorChainRows.Columns chain) {
        return new PendingAuthenticationEntity(ticketHash, chain.email(), chain.sourceIp(),
                chain.sourceUserAgent(), chain.factorTypes(), chain.challengeCodeHash(),
                chain.challengeExpiresAt(), chain.challengePublicData(), chain.attemptsLeft(),
                chain.expiresAt());
    }

    FactorChainRows.Columns chain() {
        return new FactorChainRows.Columns(email, sourceIp, sourceUserAgent, factorTypes,
                challengeCodeHash, challengeExpiresAt, challengePublicData, attemptsLeft, expiresAt);
    }
}
