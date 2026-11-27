package com.jrobertgardzinski.security.orchestration.session;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.security.domain.vo.Caller;
import com.jrobertgardzinski.security.domain.repository.SessionRepository;
import com.jrobertgardzinski.security.domain.vo.ActiveSession;
import com.jrobertgardzinski.security.domain.vo.SessionFamily;
import com.jrobertgardzinski.security.domain.vo.token.expiration.RefreshTokenExpiration;
import io.qameta.allure.Epic;
import io.qameta.allure.Feature;
import net.jqwik.api.Example;
import net.jqwik.api.Label;
import net.jqwik.api.lifecycle.BeforeTry;
import org.mockito.Mockito;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

@Epic("Use case")
@Feature("List active sessions")
class ListActiveSessionsTest {

    private static final Email EMAIL = Email.of("user@example.com");

    private SessionRepository sessionRepository;
    private ListActiveSessions listActiveSessions;

    @BeforeTry
    void init() {
        sessionRepository = Mockito.mock(SessionRepository.class);
        listActiveSessions = new ListActiveSessions(sessionRepository);
    }

    @Example
    @Label("Returns the user's active sessions from the repository")
    void returns_the_active_sessions() {
        List<ActiveSession> sessions = List.of(
                new ActiveSession(SessionFamily.start(), new RefreshTokenExpiration(LocalDateTime.now().plusHours(1))),
                new ActiveSession(SessionFamily.start(), new RefreshTokenExpiration(LocalDateTime.now().plusHours(2))));
        Mockito.when(sessionRepository.listActiveSessions(EMAIL)).thenReturn(sessions);

        assertEquals(
                new ListActiveSessions.Result.Sessions(sessions),
                listActiveSessions.execute(new ListActiveSessions.Input(() -> new Caller(EMAIL))));
    }
}
