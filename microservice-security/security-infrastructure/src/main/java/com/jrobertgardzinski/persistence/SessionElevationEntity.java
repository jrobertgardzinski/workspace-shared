package com.jrobertgardzinski.persistence;

import io.micronaut.data.annotation.Id;
import io.micronaut.data.annotation.MappedEntity;

import java.time.LocalDateTime;

/**
 * Row of {@code session_elevations} (V3). The natural key is (access token, action); {@code id} =
 * "sha256(token)|action" keeps micronaut-data simple, the trick the factor tables use — and keeps
 * the token itself out of the table, as {@code sessions} does.
 */
@MappedEntity("session_elevations")
record SessionElevationEntity(@Id String id, LocalDateTime elevatedUntil) {

    static String keyOf(String accessTokenHash, String action) {
        return accessTokenHash + "|" + action;
    }
}
