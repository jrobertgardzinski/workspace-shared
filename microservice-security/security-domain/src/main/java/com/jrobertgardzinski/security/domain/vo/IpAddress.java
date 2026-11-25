package com.jrobertgardzinski.security.domain.vo;

/**
 * Network address from which a request originates.
 *
 * <p>Built with {@link #of}, like an e-mail address: whoever holds a string that may not be an
 * address hands the use case a supplier of this, and the use case names the refusal.
 */
public record IpAddress (String value) {

    public IpAddress {
        if (!IpAddressValidator.isValid(value)) {
            throw new IllegalArgumentException("%s is not valid!".formatted(value));
        }
    }

    public static IpAddress of(String value) {
        return new IpAddress(value);
    }
}
