package com.jrobertgardzinski.security.orchestration.passwordreset;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.email.domain.InvalidEmailException;
import com.jrobertgardzinski.password.domain.HashedPassword;
import com.jrobertgardzinski.security.domain.entity.User;
import com.jrobertgardzinski.security.domain.repository.FakeMailedLinkRepository;
import com.jrobertgardzinski.security.domain.repository.FakeUserRepository;
import com.jrobertgardzinski.security.domain.vo.IpAddress;
import com.jrobertgardzinski.security.usecase.throttle.SourceThrottle;
import io.qameta.allure.Epic;
import io.qameta.allure.Feature;
import net.jqwik.api.Example;
import net.jqwik.api.Label;
import net.jqwik.api.lifecycle.BeforeTry;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Epic("Use case")
@Feature("Request password reset")
class RequestPasswordResetTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-07-30T12:00:00Z"), ZoneOffset.UTC);
    private static final IpAddress SOURCE = IpAddress.of("192.168.0.1");
    private static final Email OWNER = Email.of("owner@example.com");

    private FakeUserRepository userRepository;
    private FakeMailedLinkRepository mailedLinkRepository;
    /** Who was "mailed", in order. */
    private List<Email> mailed;

    @BeforeTry
    void init() {
        userRepository = new FakeUserRepository(CLOCK);
        mailedLinkRepository = new FakeMailedLinkRepository(CLOCK);
        mailed = new ArrayList<>();
        userRepository.save(new User(OWNER, new HashedPassword("hash:old")));
    }

    private RequestPasswordReset requestPasswordReset(int maxPerWindow) {
        return new RequestPasswordReset(
                mailedLinkRepository,
                userRepository,
                (email, token) -> mailed.add(email),
                new SourceThrottle(maxPerWindow, Duration.ofMinutes(15), CLOCK));
    }

    @Example
    @Label("An address with an account gets a pending reset and the mail")
    void a_known_address_is_minted_and_mailed() {
        RequestPasswordReset.Result result = requestPasswordReset(5).execute(new RequestPasswordReset.Input(() -> OWNER, () -> SOURCE));

        assertInstanceOf(RequestPasswordReset.Result.LinkSent.class, result);
        assertTrue(mailedLinkRepository.hasPendingResetFor(OWNER));
        assertEquals(List.of(OWNER), mailed);
    }

    @Example
    @Label("An address with no account is named apart, and nothing is minted or mailed")
    void an_unknown_address_is_left_alone() {
        Email stranger = Email.of("stranger@example.com");

        RequestPasswordReset.Result result = requestPasswordReset(5).execute(new RequestPasswordReset.Input(() -> stranger, () -> SOURCE));

        assertInstanceOf(RequestPasswordReset.Result.UserNotFound.class, result);
        assertFalse(mailedLinkRepository.hasPendingResetFor(stranger));
        assertTrue(mailed.isEmpty());
    }

    @Example
    @Label("An address the domain cannot construct is a named refusal, not an exception")
    void an_unreadable_address_is_a_refusal() {
        RequestPasswordReset requestPasswordReset = requestPasswordReset(5);

        assertInstanceOf(
                RequestPasswordReset.Result.UnreadableEmail.class,
                requestPasswordReset.execute(new RequestPasswordReset.Input(() -> Email.of("not-an-address"), () -> SOURCE)));
        assertInstanceOf(
                RequestPasswordReset.Result.UnreadableEmail.class,
                requestPasswordReset.execute(new RequestPasswordReset.Input(() -> { throw InvalidEmailException.missing(); }, () -> SOURCE)));
        assertTrue(mailed.isEmpty());
    }

    @Example
    @Label("A source the domain cannot construct is a named refusal, and nothing is looked up or mailed")
    void an_unreadable_source_is_a_refusal() {
        RequestPasswordReset.Result result =
                requestPasswordReset(5).execute(new RequestPasswordReset.Input(() -> OWNER, () -> IpAddress.of("not-an-address")));

        assertInstanceOf(RequestPasswordReset.Result.UnreadableIpAddress.class, result);
        assertFalse(mailedLinkRepository.hasPendingResetFor(OWNER));
        assertTrue(mailed.isEmpty());
    }

    @Example
    @Label("A source that spent its window is throttled before anything is read or mailed")
    void a_spent_window_is_throttled() {
        RequestPasswordReset requestPasswordReset = requestPasswordReset(1);
        requestPasswordReset.execute(new RequestPasswordReset.Input(() -> OWNER, () -> SOURCE));

        RequestPasswordReset.Result.Throttled throttled = assertInstanceOf(
                RequestPasswordReset.Result.Throttled.class,
                requestPasswordReset.execute(new RequestPasswordReset.Input(() -> OWNER, () -> SOURCE)));

        assertTrue(throttled.retryAfterSeconds() > 0);
        assertEquals(List.of(OWNER), mailed, "only the first attempt was mailed");
    }

    @Example
    @Label("An unreadable address still costs its source one of the window")
    void an_unreadable_address_counts_against_the_window() {
        RequestPasswordReset requestPasswordReset = requestPasswordReset(1);
        requestPasswordReset.execute(new RequestPasswordReset.Input(() -> Email.of("not-an-address"), () -> SOURCE));

        assertInstanceOf(
                RequestPasswordReset.Result.Throttled.class,
                requestPasswordReset.execute(new RequestPasswordReset.Input(() -> OWNER, () -> SOURCE)));
        assertTrue(mailed.isEmpty());
    }
}
