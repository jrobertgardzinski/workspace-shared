package com.jrobertgardzinski.security.application.feature.support;

import com.jrobertgardzinski.security.config.bruteforce.BruteForceConfig;
import com.jrobertgardzinski.security.domain.AccessTokenMintPort;
import com.jrobertgardzinski.security.domain.repository.AuthenticationBlockRepository;
import com.jrobertgardzinski.security.domain.repository.EnrolledFactorRepository;
import com.jrobertgardzinski.security.domain.repository.RejectedAuthenticationRepository;
import com.jrobertgardzinski.security.domain.repository.SessionRepository;
import com.jrobertgardzinski.security.domain.repository.UserRepository;
import com.jrobertgardzinski.security.domain.vo.SessionTokensConfig;
import com.jrobertgardzinski.security.orchestration.authentication.Authentication;
import com.jrobertgardzinski.security.orchestration.authentication.ContinueAuthentication;
import com.jrobertgardzinski.security.usecase.authentication.BlockDurationPolicy;
import com.jrobertgardzinski.security.usecase.authentication.AccountStillSignsIn;
import com.jrobertgardzinski.security.usecase.authentication.BruteForceGuard;
import com.jrobertgardzinski.security.usecase.authentication.CleanBruteForceRecords;
import com.jrobertgardzinski.security.usecase.authentication.GenerateSession;
import com.jrobertgardzinski.security.usecase.authentication.RequireVerifiedEmail;
import com.jrobertgardzinski.security.usecase.authentication.UpdateBruteForceRecords;
import com.jrobertgardzinski.security.usecase.mfa.MfaChain;
import com.jrobertgardzinski.security.usecase.mfa.OpenMfaChain;
import com.jrobertgardzinski.security.usecase.mfa.PendingAuthenticationRepository;
import com.jrobertgardzinski.security.usecase.mfa.PresentProof;
import com.jrobertgardzinski.security.usecase.password.VerifyPassword;
import com.jrobertgardzinski.security.usecase.throttle.SourceThrottle;

import java.time.Clock;

/**
 * The two halves of a sign-in, assembled from their steps the way {@code BeanFactory} assembles
 * them, for the tests that drive a sign-in from start to session.
 */
public record SignIns(Authentication authentication, ContinueAuthentication continueAuthentication) {

    public static SignIns assemble(
            UserRepository userRepository,
            RejectedAuthenticationRepository rejectedAuthenticationRepository,
            AuthenticationBlockRepository authenticationBlockRepository,
            SessionRepository sessionRepository,
            VerifyPassword verifyPassword,
            BruteForceConfig bruteForceConfig,
            SessionTokensConfig sessionTokensConfig,
            Clock clock,
            BlockDurationPolicy blockDurationPolicy,
            AccessTokenMintPort accessTokenMint,
            EnrolledFactorRepository enrolledFactorRepository,
            MfaChain mfaChain,
            PendingAuthenticationRepository pendingAuthenticationRepository,
            OpenMfaChain openMfaChain,
            SourceThrottle sourceThrottle) {

        var requireVerifiedEmail = new RequireVerifiedEmail(userRepository);
        var generateSession = new GenerateSession(sessionRepository, clock, sessionTokensConfig, accessTokenMint);
        var updateBruteForceRecords = new UpdateBruteForceRecords(rejectedAuthenticationRepository, clock);

        return new SignIns(
                new Authentication(
                        new BruteForceGuard(
                                rejectedAuthenticationRepository, authenticationBlockRepository,
                                clock, bruteForceConfig, blockDurationPolicy),
                        verifyPassword, userRepository, requireVerifiedEmail, generateSession,
                        new CleanBruteForceRecords(rejectedAuthenticationRepository),
                        updateBruteForceRecords,
                        enrolledFactorRepository, openMfaChain, sourceThrottle),
                new ContinueAuthentication(
                        new PresentProof(mfaChain, pendingAuthenticationRepository, clock),
                        generateSession,
                        new AccountStillSignsIn(userRepository, requireVerifiedEmail),
                        updateBruteForceRecords, sourceThrottle));
    }
}
