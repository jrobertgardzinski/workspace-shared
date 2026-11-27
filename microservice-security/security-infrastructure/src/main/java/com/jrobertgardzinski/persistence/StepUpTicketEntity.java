package com.jrobertgardzinski.persistence;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.data.annotation.Id;
import io.micronaut.data.annotation.MappedEntity;
import io.micronaut.data.annotation.TypeDef;
import io.micronaut.data.model.DataType;

import java.time.LocalDateTime;

/**
 * Row of {@code step_up_tickets} (V3): a step-up in flight, addressed by the SHA-256 of its ticket.
 * {@code accessToken} is ciphertext ({@link JdbcStepUpRepository}); the chain's columns are the
 * ones {@code pending_authentications} has, the address prefixed because the step-up has its own.
 */
@MappedEntity("step_up_tickets")
record StepUpTicketEntity(
        @Id String ticketHash,
        String email,
        String accessToken,
        String action,
        String chainEmail,
        @Nullable String sourceIp,
        @Nullable String sourceUserAgent,
        @TypeDef(type = DataType.STRING_ARRAY) String[] factorTypes,
        @Nullable String challengeCodeHash,
        @Nullable LocalDateTime challengeExpiresAt,
        @Nullable String challengePublicData,
        int attemptsLeft,
        LocalDateTime expiresAt) {

    static StepUpTicketEntity of(String ticketHash, String email, String encryptedAccessToken, String action,
                                 FactorChainRows.Columns chain) {
        return new StepUpTicketEntity(ticketHash, email, encryptedAccessToken, action, chain.email(),
                chain.sourceIp(), chain.sourceUserAgent(), chain.factorTypes(), chain.challengeCodeHash(),
                chain.challengeExpiresAt(), chain.challengePublicData(), chain.attemptsLeft(),
                chain.expiresAt());
    }

    FactorChainRows.Columns chain() {
        return new FactorChainRows.Columns(chainEmail, sourceIp, sourceUserAgent, factorTypes,
                challengeCodeHash, challengeExpiresAt, challengePublicData, attemptsLeft, expiresAt);
    }
}
