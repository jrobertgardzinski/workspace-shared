package com.jrobertgardzinski.security.usecase.authentication;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.security.domain.entity.SessionTokens;
import com.jrobertgardzinski.security.domain.AccessTokenMintPort;
import com.jrobertgardzinski.security.domain.repository.SessionRepository;
import com.jrobertgardzinski.security.domain.vo.SessionFamily;
import com.jrobertgardzinski.security.domain.vo.SessionTokensConfig;

import java.time.Clock;

public class GenerateSession {

    private final SessionRepository sessionRepository;
    private final Clock clock;
    private final SessionTokensConfig config;
    private final AccessTokenMintPort accessTokenMint;

    public GenerateSession(
                    SessionRepository sessionRepository,
                    Clock clock,
                    SessionTokensConfig config,
                    AccessTokenMintPort accessTokenMint) {
        this.sessionRepository = sessionRepository;
        this.clock = clock;
        this.config = config;
        this.accessTokenMint = accessTokenMint;
    }

    public SessionTokens create(Email email) {

        // each authentication starts a fresh session lineage
        return sessionRepository.create(
                SessionTokens.createFor(email, config, clock, accessTokenMint),
                SessionFamily.start());
    }
}
