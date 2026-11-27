package com.jrobertgardzinski.security.orchestration.session;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.security.domain.entity.SessionTokens;
import com.jrobertgardzinski.security.domain.repository.SessionRepository;
import com.jrobertgardzinski.security.domain.vo.AccessTokenValidityInHours;
import com.jrobertgardzinski.security.domain.vo.RefreshTokenValidityInHours;
import com.jrobertgardzinski.security.domain.vo.SessionFamily;
import com.jrobertgardzinski.security.domain.vo.SessionRefreshRequest;
import com.jrobertgardzinski.security.domain.vo.SessionStatus;
import com.jrobertgardzinski.security.domain.vo.SessionTokensConfig;
import com.jrobertgardzinski.security.domain.vo.StoredSession;
import com.jrobertgardzinski.security.domain.vo.token.RefreshToken;
import com.jrobertgardzinski.security.domain.vo.token.expiration.RefreshTokenExpiration;
import io.qameta.allure.Epic;
import io.qameta.allure.Feature;
import net.jqwik.api.Example;
import net.jqwik.api.Label;
import net.jqwik.api.lifecycle.BeforeTry;
import org.mockito.Mockito;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

@Epic("Use case")
@Feature("Refresh session")
class RefreshSessionTest {

    record Given(Email email, RefreshToken refreshToken, SessionRefreshRequest request) {}
    private static final Given GIVEN = given();
    private static Given given() {
        Email email = Email.of("user@example.com");
        RefreshToken refreshToken = new RefreshToken("refresh-token");
        return new Given(email, refreshToken, new SessionRefreshRequest(refreshToken));
    }
    private static final SessionFamily FAMILY = new SessionFamily(UUID.fromString("00000000-0000-0000-0000-000000000001"));

    private static final SessionTokensConfig CONFIG = new SessionTokensConfig(
            new RefreshTokenValidityInHours(24),
            new AccessTokenValidityInHours(1));
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC);
    /** The ceiling on a whole sign-in, however often it is refreshed. */
    private static final java.time.Duration MAX_LIFETIME = java.time.Duration.ofDays(30);

    private SessionRepository sessionRepository;
    private RefreshSession refreshSession;

    @BeforeTry
    void init() {
        sessionRepository = Mockito.mock(SessionRepository.class);
        // rotateAndCreate is a default method on the port — the use case calls it because the
        // rotation and the successor's write must be ONE step (a concurrent revokeFamily between
        // them leaves a live session in a revoked lineage).
        //
        // thenCallRealMethod, NOT a hand-written answer. The first version transcribed the default's
        // body here and claimed the examples "drive the real default"; they drove a frozen copy, so
        // changing the port's default — adding a revokeFamily on a lost rotation, say, or a
        // condition on the family — would have left this whole suite green while the use case and
        // the port drifted apart. A test that cannot fail for the reason it names is the defect
        // this project spent two days removing. markRotated and create stay stubbable per example,
        // which is all these cases actually need to steer.
        Mockito.when(sessionRepository.rotateAndCreate(Mockito.any(), Mockito.any(), Mockito.any()))
                .thenCallRealMethod();
        refreshSession = new RefreshSession(sessionRepository, CLOCK, CONFIG, com.jrobertgardzinski.security.domain.AccessTokenMintPort.RANDOM, MAX_LIFETIME);
    }

    @Example
    @Label("ReuseDetected: losing the rotation race is treated exactly like replaying a stolen token")
    void losing_the_rotation_race_revokes_the_family() {
        // The row still read ACTIVE when this request looked at it — and by the time it tried to
        // rotate, somebody else already had. That "somebody" is either the user's other tab or a
        // thief holding a copy of the same token, and from here the two are indistinguishable.
        //
        // Before the rotation became conditional, BOTH callers wrote ROTATED and BOTH minted a
        // successor: one session forked into two live chains and the theft was undetectable. The
        // conservative reading is the only safe one — a benign double refresh costs a sign-in, an
        // undetected stolen token costs the account.
        StoredSession session = storedSession(LocalDateTime.now(CLOCK).plusHours(1), SessionStatus.ACTIVE);
        Mockito.when(sessionRepository.findByRefreshToken(GIVEN.refreshToken))
                .thenReturn(Optional.of(session));
        Mockito.when(sessionRepository.markRotated(GIVEN.refreshToken)).thenReturn(false);

        RefreshSession.Result result = refreshSession.execute(new RefreshSession.Input(GIVEN.request));

        assertInstanceOf(RefreshSession.Result.ReuseDetected.class, result);
        assertAll(
                () -> Mockito.verify(sessionRepository).revokeFamily(FAMILY),
                () -> Mockito.verify(sessionRepository, Mockito.never())
                        .create(Mockito.any(), Mockito.any())
        );
    }

    @Example
    @Label("Refreshed: an active, unexpired token rotates to a new one in the same family")
    void refreshed_when_active_and_not_expired() {
        StoredSession session = storedSession(LocalDateTime.now(CLOCK).plusHours(1), SessionStatus.ACTIVE);
        SessionTokens createdTokens = SessionTokens.createFor(GIVEN.email, CONFIG, CLOCK, com.jrobertgardzinski.security.domain.AccessTokenMintPort.RANDOM);
        Mockito.when(sessionRepository.findByRefreshToken(GIVEN.refreshToken))
                .thenReturn(Optional.of(session));
        Mockito.when(sessionRepository.create(Mockito.any(), Mockito.eq(FAMILY)))
                .thenReturn(createdTokens);
        // this caller wins the rotation — the conditional write changed a row
        Mockito.when(sessionRepository.markRotated(GIVEN.refreshToken)).thenReturn(true);

        RefreshSession.Result result = refreshSession.execute(new RefreshSession.Input(GIVEN.request));

        RefreshSession.Result.Refreshed refreshed = assertInstanceOf(RefreshSession.Result.Refreshed.class, result);
        assertAll(
                () -> assertEquals(createdTokens, refreshed.sessionTokens()),
                () -> Mockito.verify(sessionRepository).markRotated(GIVEN.refreshToken),
                () -> Mockito.verify(sessionRepository).create(Mockito.any(), Mockito.eq(FAMILY)),
                () -> Mockito.verify(sessionRepository, Mockito.never()).revokeFamily(Mockito.any())
        );
    }

    @Example
    @Label("Expired: an active but expired token is rejected, nothing is rotated")
    void expired_when_active_but_expired() {
        StoredSession session = storedSession(LocalDateTime.now(CLOCK).minusHours(1), SessionStatus.ACTIVE);
        Mockito.when(sessionRepository.findByRefreshToken(GIVEN.refreshToken))
                .thenReturn(Optional.of(session));

        RefreshSession.Result result = refreshSession.execute(new RefreshSession.Input(GIVEN.request));

        RefreshSession.Result.Expired expired = assertInstanceOf(RefreshSession.Result.Expired.class, result);
        assertAll(
                () -> assertEquals(GIVEN.email, expired.email()),
                () -> Mockito.verify(sessionRepository, Mockito.never()).markRotated(Mockito.any()),
                () -> Mockito.verify(sessionRepository, Mockito.never()).create(Mockito.any(), Mockito.any())
        );
    }

    @Example
    @Label("NotFound: no session matches the refresh token")
    void not_found_when_no_session() {
        Mockito.when(sessionRepository.findByRefreshToken(GIVEN.refreshToken))
                .thenReturn(Optional.empty());

        RefreshSession.Result result = refreshSession.execute(new RefreshSession.Input(GIVEN.request));

        assertInstanceOf(RefreshSession.Result.NotFound.class, result);
        Mockito.verify(sessionRepository, Mockito.never()).create(Mockito.any(), Mockito.any());
    }

    @Example
    @Label("ReuseDetected: replaying a rotated token revokes the whole family")
    void reuse_detected_when_token_already_rotated() {
        StoredSession session = storedSession(LocalDateTime.now(CLOCK).plusHours(1), SessionStatus.ROTATED);
        Mockito.when(sessionRepository.findByRefreshToken(GIVEN.refreshToken))
                .thenReturn(Optional.of(session));

        RefreshSession.Result result = refreshSession.execute(new RefreshSession.Input(GIVEN.request));

        assertInstanceOf(RefreshSession.Result.ReuseDetected.class, result);
        assertAll(
                () -> Mockito.verify(sessionRepository).revokeFamily(FAMILY),
                () -> Mockito.verify(sessionRepository, Mockito.never()).create(Mockito.any(), Mockito.any())
        );
    }

    @Example
    @Label("A lineage past its absolute lifetime is over, however fresh this token is")
    void a_session_cannot_be_refreshed_for_ever() {
        // the token itself is perfectly good — it was minted minutes ago by the previous refresh —
        // but the sign-in it belongs to began 31 days back
        StoredSession old = new StoredSession(GIVEN.email,
                new RefreshTokenExpiration(LocalDateTime.now(CLOCK).plusHours(24)), FAMILY,
                SessionStatus.ACTIVE, LocalDateTime.now(CLOCK).minusDays(31));
        Mockito.when(sessionRepository.findByRefreshToken(GIVEN.refreshToken))
                .thenReturn(Optional.of(old));

        RefreshSession.Result result = refreshSession.execute(new RefreshSession.Input(GIVEN.request));

        assertInstanceOf(RefreshSession.Result.Expired.class, result);
        assertAll(
                () -> Mockito.verify(sessionRepository, Mockito.never()).create(Mockito.any(), Mockito.any()),
                // the rotated rows go too: left behind, presenting this token again would be
                // reported as THEFT, for a session that simply grew old
                () -> Mockito.verify(sessionRepository).revokeFamily(FAMILY)
        );
    }

    @Example
    @Label("A lineage inside its lifetime refreshes as usual")
    void a_young_session_is_untouched_by_the_ceiling() {
        StoredSession young = storedSession(LocalDateTime.now(CLOCK).plusHours(24), SessionStatus.ACTIVE);
        Mockito.when(sessionRepository.findByRefreshToken(GIVEN.refreshToken))
                .thenReturn(Optional.of(young));
        Mockito.when(sessionRepository.markRotated(GIVEN.refreshToken)).thenReturn(true);
        Mockito.when(sessionRepository.create(Mockito.any(), Mockito.any()))
                .thenAnswer(call -> call.getArgument(0));

        assertInstanceOf(RefreshSession.Result.Refreshed.class, refreshSession.execute(new RefreshSession.Input(GIVEN.request)));
    }

    private static StoredSession storedSession(LocalDateTime refreshExpiry, SessionStatus status) {
        // started an hour ago: well inside any ceiling, so these examples are about the other rules
        return new StoredSession(GIVEN.email, new RefreshTokenExpiration(refreshExpiry), FAMILY, status,
                LocalDateTime.now(CLOCK).minusHours(1));
    }
}
