package com.jrobertgardzinski.persistence;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.data.annotation.Id;
import io.micronaut.data.annotation.MappedEntity;

import java.time.LocalDateTime;

/**
 * Row of {@code enrolment_challenges} (V3): one half-finished enrolment per (user, factor type).
 * {@code id} = "email|type", the trick {@link EnrolledFactorEntity} uses; {@code secretMaterial} is
 * stored the way {@code enrolled_factors} stores it — a TOTP seed encrypted, an address as it is.
 */
@MappedEntity("enrolment_challenges")
record EnrolmentChallengeEntity(
        @Id String id,
        String userEmail,
        String factorType,
        @Nullable String secretMaterial,
        @Nullable String challengeCodeHash,
        @Nullable LocalDateTime challengeExpiresAt,
        @Nullable String challengePublicData,
        int attemptsLeft,
        LocalDateTime deadline) {
}
