package com.jrobertgardzinski.security.application.federation;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.security.domain.vo.IpAddress;
import com.jrobertgardzinski.security.domain.vo.ProviderIdentity;
import com.jrobertgardzinski.security.domain.vo.Source;
import com.jrobertgardzinski.security.usecase.federation.FederatedSignIn;

/**
 * The bridge for signing in with an identity a provider vouched for. The framework side has done
 * the OAuth dance and hands over what the provider asserted, as plain strings; this builds the
 * domain's identity from it and hands back what the use case decided.
 */
public final class FederationService {

    private final FederatedSignIn federatedSignIn;

    public FederationService(FederatedSignIn federatedSignIn) {
        this.federatedSignIn = federatedSignIn;
    }

    /**
     * {@code ipAddress} and {@code userAgent} say where the provider's callback came from: if a
     * factor chain opens, its wrong proofs are charged to that address against this account,
     * exactly as after a password sign-in.
     */
    public FederatedSignIn.Result signIn(
                    String provider,
                    String subject,
                    String email,
                    boolean emailVerified,
                    String ipAddress,
                    String userAgent) {

        return federatedSignIn.execute(
                () -> new ProviderIdentity(
                        provider,
                        subject,
                        Email.of(email),
                        emailVerified),
                () -> new Source(
                        IpAddress.of(ipAddress),
                        userAgent));
    }
}
