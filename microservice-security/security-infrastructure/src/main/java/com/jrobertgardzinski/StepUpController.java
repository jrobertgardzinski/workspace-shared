package com.jrobertgardzinski;

import com.jrobertgardzinski.security.application.mfa.StepUpService;
import com.jrobertgardzinski.security.orchestration.mfa.ContinueStepUp;
import com.jrobertgardzinski.security.orchestration.mfa.StepUp;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Post;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;

import java.util.Map;

/**
 * Step-up authentication: re-prove yourself for a sensitive action. {@code POST /account/step-up}
 * begins it (the per-action policy decides whether a password and/or factors are needed);
 * {@code POST /account/step-up/factor} walks the factor chain. Passing it elevates the caller's
 * access token for a short window, which the sensitive endpoint then consumes. {@link
 * AuthorizationFilter} has already authorized the caller and published the email.
 */
@ExecuteOn(TaskExecutors.BLOCKING)
@Controller("/account/step-up")
final class StepUpController {

    private final StepUpService stepUpService;

    StepUpController(StepUpService stepUpService) {
        this.stepUpService = stepUpService;
    }

    @Post(consumes = MediaType.APPLICATION_JSON, produces = MediaType.APPLICATION_JSON)
    HttpResponse<Map<String, Object>> start(HttpRequest<?> request, @Body Map<String, String> body) {
        StepUp.Result result = stepUpService.start(
                RequestCaller.email(request),
                RequestCaller.bearerToken(request),
                JsonBody.text(body, "action"),
                JsonBody.text(body, "password"));
        return switch (result) {
            case StepUp.Result.Elevated elevated ->
                    HttpResponse.ok(Map.of("status", "ELEVATED"));
            case StepUp.Result.FactorRequired next ->
                    HttpResponse.<Map<String, Object>>status(HttpStatus.ACCEPTED)
                            .body(MfaBody.stepUp(next.ticket(), next.nextFactor().value(), next.challengeData()));
            case StepUp.Result.WrongPassword wrong ->
                    HttpResponse.<Map<String, Object>>status(HttpStatus.UNAUTHORIZED)
                            .body(Map.of("status", "WRONG_PASSWORD"));
            // the account was deleted while this token still worked: nothing to re-prove for,
            // and the 401 is what makes the UI sign out — the code says it is not a wrong password
            case StepUp.Result.AccountGone gone ->
                    HttpResponse.<Map<String, Object>>status(HttpStatus.UNAUTHORIZED)
                            .body(Map.of("status", "ACCOUNT_GONE"));
            // 409, not 401: nothing the caller can type would help. They are who they say they
            // are; the account simply carries nothing to re-prove with, and the way out is to
            // enrol a factor — which is a SECOND_FACTORS action and therefore still reachable.
            case StepUp.Result.NothingToProveWith nothing ->
                    HttpResponse.<Map<String, Object>>status(HttpStatus.CONFLICT)
                            .body(Map.of("status", "ENROL_A_FACTOR_FIRST"));
            // an unknown name is a client error, not an elevation minted for something nobody
            // would ever consume
            case StepUp.Result.UnknownAction unknown ->
                    HttpResponse.badRequest(Map.of("status", "UNKNOWN_ACTION"));
            case StepUp.Result.Throttled throttled ->
                    tooManyAttempts(throttled.retryAfterSeconds());
            // the address comes from the token the filter has just let through, so this is a token
            // that names nobody: answered as the filter answers a request with no caller
            case StepUp.Result.UnreadableCaller unreadable ->
                    HttpResponse.<Map<String, Object>>status(HttpStatus.UNAUTHORIZED)
                            .body(Refusal.of("NOT_AUTHENTICATED"));
            // the same, for the token itself: there is no session to mark as re-proven
            case StepUp.Result.UnreadableToken unreadable ->
                    HttpResponse.<Map<String, Object>>status(HttpStatus.UNAUTHORIZED)
                            .body(Refusal.of("NOT_AUTHENTICATED"));
        };
    }

    @Post(value = "/factor", consumes = MediaType.APPLICATION_JSON, produces = MediaType.APPLICATION_JSON)
    HttpResponse<Map<String, Object>> factor(HttpRequest<?> request, @Body Map<String, String> body) {
        ContinueStepUp.Result factorResult = stepUpService.presentFactor(
                RequestCaller.email(request),
                JsonBody.text(body, "stepUpTicket"),
                JsonBody.text(body, "proof"));
        return switch (factorResult) {
            case ContinueStepUp.Result.Elevated elevated ->
                    HttpResponse.ok(Map.of("status", "ELEVATED"));
            case ContinueStepUp.Result.FactorRequired next ->
                    HttpResponse.<Map<String, Object>>status(HttpStatus.ACCEPTED)
                            .body(MfaBody.stepUp(next.ticket(), next.nextFactor().value(), next.challengeData()));
            case ContinueStepUp.Result.WrongProof wrong ->
                    HttpResponse.<Map<String, Object>>status(HttpStatus.UNAUTHORIZED)
                            .body(Map.of("status", "WRONG_CODE", "attemptsLeft", wrong.attemptsLeft()));
            case ContinueStepUp.Result.TooManyAttempts tooMany ->
                    HttpResponse.<Map<String, Object>>status(HttpStatus.UNAUTHORIZED)
                            .body(Map.of("status", "TOO_MANY_ATTEMPTS"));
            case ContinueStepUp.Result.InvalidTicket invalid ->
                    HttpResponse.<Map<String, Object>>status(HttpStatus.UNAUTHORIZED)
                            .body(Map.of("status", "INVALID_TICKET"));
            case ContinueStepUp.Result.MissingTicketOrProof missing ->
                    HttpResponse.badRequest(Map.of("status", "BAD_REQUEST"));
            case ContinueStepUp.Result.Throttled throttled ->
                    tooManyAttempts(throttled.retryAfterSeconds());
            // the address comes from the token the filter has just let through, so this is a token
            // that names nobody: answered as the filter answers a request with no caller
            case ContinueStepUp.Result.UnreadableCaller unreadable ->
                    HttpResponse.<Map<String, Object>>status(HttpStatus.UNAUTHORIZED)
                            .body(Refusal.of("NOT_AUTHENTICATED"));
        };
    }

    /** A 429 that says when to come back. */
    private static HttpResponse<Map<String, Object>> tooManyAttempts(long retryAfterSeconds) {
        return HttpResponse.<Map<String, Object>>status(HttpStatus.TOO_MANY_REQUESTS)
                .header("Retry-After", String.valueOf(retryAfterSeconds))
                .body(Map.of("status", "TOO_MANY_STEP_UP_ATTEMPTS"));
    }
}
