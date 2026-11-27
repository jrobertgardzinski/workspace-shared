package com.jrobertgardzinski.persistence;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.security.domain.vo.FactorType;
import com.jrobertgardzinski.security.usecase.mfa.Challenge;
import com.jrobertgardzinski.security.usecase.mfa.EnrolmentChallengeRepository;
import com.jrobertgardzinski.security.usecase.mfa.EnrolmentChallengeRepository.PendingEnrolment;

import java.time.Duration;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What BOTH {@link EnrolmentChallengeRepository} adapters must do (see
 * {@link PendingAuthenticationRepositoryContract} for why there is a contract at all).
 *
 * <p>The deadline is the part with history: every entry carries its own, because a TOTP enrolment
 * has no challenge to borrow one from — the sweeper that assumed it did threw on the first such
 * entry and left abandoned seeds confirmable for ever ({@code EnrolmentSweeperTest}). The stores
 * here are built with a 15-minute window.
 */
public final class EnrolmentChallengeRepositoryContract {

    public static final int WINDOW_MINUTES = 15;

    private static final String SEED = "JBSWY3DPEHPK3PXP";

    private EnrolmentChallengeRepositoryContract() {
    }

    public static void anEnrolmentIsKeptPerUserAndFactorType(EnrolmentChallengeRepository store, MovableClock clock) {
        Email alice = PendingAuthenticationRepositoryContract.someone("alice");
        Email bob = PendingAuthenticationRepositoryContract.someone("bob");
        LocalDateTime now = LocalDateTime.now(clock);
        PendingEnrolment totp = PendingEnrolment.beginning(SEED, null);
        PendingEnrolment mail = PendingEnrolment.beginning(alice.value(),
                Challenge.secret("mailed-code-hash", now.plusMinutes(5)));
        // a passkey's material arrives with the confirming proof; until then it is BLANK, and blank
        // is what WebauthnFactor reads as "pending" — it must not come back as something else
        PendingEnrolment passkey = PendingEnrolment.beginning("",
                Challenge.withPublicData("nonce-hash", now.plusMinutes(5), "the-nonce"));

        store.put(alice, FactorType.TOTP, totp);
        store.put(alice, FactorType.EMAIL_CODE, mail);
        store.put(bob, FactorType.WEBAUTHN, passkey);

        assertThat(store.get(alice, FactorType.TOTP)).contains(totp);
        assertThat(store.get(alice, FactorType.EMAIL_CODE)).contains(mail);
        assertThat(store.get(bob, FactorType.WEBAUTHN)).contains(passkey);
        assertThat(store.get(bob, FactorType.TOTP)).as("bob started no TOTP enrolment").isEmpty();
        assertThat(store.get(alice, FactorType.WEBAUTHN)).isEmpty();

        PendingEnrolment afterMiss = totp.afterWrongProof();
        store.put(alice, FactorType.TOTP, afterMiss);
        assertThat(store.get(alice, FactorType.TOTP))
                .as("a wrong proof is written over the entry, one attempt fewer")
                .contains(afterMiss);

        store.remove(alice, FactorType.TOTP);
        assertThat(store.get(alice, FactorType.TOTP)).isEmpty();
        assertThat(store.get(alice, FactorType.EMAIL_CODE)).as("only that factor's enrolment ends").contains(mail);
        store.remove(alice, FactorType.TOTP);   // removing what is not there is not an error
    }

    /**
     * A challenge factor's entry dies with its challenge; a TOTP entry gets the store's own
     * window, and without one an enrolment seed that never expires is confirmable for ever.
     */
    public static void anEnrolmentPastItsDeadlineIsAsGoodAsAbsent(EnrolmentChallengeRepository store,
                                                                  MovableClock clock, Runnable twinsSweep) {
        Email carol = PendingAuthenticationRepositoryContract.someone("carol");
        LocalDateTime now = LocalDateTime.now(clock);
        store.put(carol, FactorType.TOTP, PendingEnrolment.beginning(SEED, null));
        store.put(carol, FactorType.EMAIL_CODE, PendingEnrolment.beginning(carol.value(),
                Challenge.secret("mailed-code-hash", now.plusMinutes(5))));

        clock.advance(Duration.ofMinutes(6));
        twinsSweep.run();
        assertThat(store.get(carol, FactorType.EMAIL_CODE)).as("the mailed code has expired, and the entry with it")
                .isEmpty();
        assertThat(store.get(carol, FactorType.TOTP)).as("the TOTP window is the store's, and it is still open")
                .isPresent();

        clock.advance(Duration.ofMinutes(WINDOW_MINUTES - 6 + 1));
        twinsSweep.run();
        assertThat(store.get(carol, FactorType.TOTP)).as("an abandoned TOTP seed must not stay confirmable")
                .isEmpty();
    }
}
