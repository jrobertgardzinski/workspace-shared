package com.jrobertgardzinski;

import com.jrobertgardzinski.security.application.session.SessionService;
import com.jrobertgardzinski.security.domain.vo.ActiveSession;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import com.jrobertgardzinski.security.orchestration.session.RevokeAllSessions;
import com.jrobertgardzinski.security.orchestration.session.ListActiveSessions;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Controller;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Post;

import java.util.Map;

/**
 * HTTP entry point for the caller's own sessions. A protected resource: {@link AuthorizationFilter}
 * has already authorized the access token and published the caller's email. {@code GET /sessions}
 * lists the active sessions; {@code POST /sessions/revoke-all} logs out everywhere (the presented
 * access token is itself one of the sessions revoked, so it stops working right after).
 */
// controllers do blocking work (JDBC, the mail service's HTTP client) — keep it off the event loop
@ExecuteOn(TaskExecutors.BLOCKING)
@Controller("/sessions")
class SessionsController {

    private final SessionService sessionService;

    SessionsController(SessionService sessionService) {
        this.sessionService = sessionService;
    }

    @Get(produces = MediaType.APPLICATION_JSON)
    public HttpResponse<Map<String, Object>> list(HttpRequest<?> request) {
        return switch (sessionService.list(RequestCaller.email(request))) {
            case ListActiveSessions.Result.Sessions sessions ->
                    HttpResponse.ok(Map.of("sessions", sessions.sessions().stream()
                            .map(SessionsController::toJson)
                            .toList()));
            // the address comes from the token the filter has just let through, so this is a token
            // that names nobody: answered as the filter answers a request with no caller
            case ListActiveSessions.Result.UnreadableCaller unreadable ->
                    HttpResponse.<Map<String, Object>>status(HttpStatus.UNAUTHORIZED)
                            .body(Refusal.of("NOT_AUTHENTICATED"));
        };
    }

    @Post(value = "/revoke-all", consumes = MediaType.ALL, produces = MediaType.APPLICATION_JSON)
    public HttpResponse<Map<String, Object>> revokeAll(HttpRequest<?> request) {
        return switch (sessionService.revokeAll(RequestCaller.email(request))) {
            case RevokeAllSessions.Result.Revoked revoked ->
                    HttpResponse.ok(Map.of("status", "ALL_SESSIONS_REVOKED"));
            // the address comes from the token the filter has just let through, so this is a token
            // that names nobody: answered as the filter answers a request with no caller
            case RevokeAllSessions.Result.UnreadableCaller unreadable ->
                    HttpResponse.<Map<String, Object>>status(HttpStatus.UNAUTHORIZED)
                            .body(Refusal.of("NOT_AUTHENTICATED"));
        };
    }

    private static Map<String, Object> toJson(ActiveSession session) {
        return Map.of(
                "family", session.family().value().toString(),
                "expiresAt", session.refreshTokenExpiration().value().toString());
    }
}
