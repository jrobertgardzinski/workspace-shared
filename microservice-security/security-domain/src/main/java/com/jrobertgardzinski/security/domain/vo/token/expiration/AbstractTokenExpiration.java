package com.jrobertgardzinski.security.domain.vo.token.expiration;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Objects;

/**
 * The moment something stops being valid.
 *
 * <p>Each kind of deadline is a type of its own, so one cannot be handed in where another is
 * expected — a session carries two of them side by side. What "expired" means is decided here,
 * once, and it is {@code final}: no kind gets to answer that question its own way.
 */
public abstract class AbstractTokenExpiration {

    private final LocalDateTime value;

    protected AbstractTokenExpiration(LocalDateTime value) {
        this.value = value;
    }

    public final LocalDateTime value() {
        return value;
    }

    public final boolean hasExpired(Clock clock) {
        return LocalDateTime.now(clock).isAfter(value);
    }

    /** Same KIND of deadline, same moment: an access token's expiry is never a refresh token's. */
    @Override
    public final boolean equals(Object o) {
        if (this == o) return true;
        return o != null && getClass() == o.getClass() && value.equals(((AbstractTokenExpiration) o).value);
    }

    @Override
    public final int hashCode() {
        return Objects.hash(getClass(), value);
    }

    @Override
    public String toString() {
        return value.toString();
    }
}
