package com.jrobertgardzinski;

import com.jrobertgardzinski.security.application.mfa.MfaService;
import com.jrobertgardzinski.security.orchestration.mfa.GenerateRecoveryCodes;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import com.jrobertgardzinski.security.orchestration.mfa.CountUnusedRecoveryCodes;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Post;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;

import java.util.Map;

/**
 * A signed-in user's recovery codes: {@code POST} mints a fresh batch — the plain codes appear in
 * this one response and never again (only hashes are stored); any previous batch dies with it.
 * {@code GET} says how many remain unspent. {@link AuthorizationFilter} has already authorized
 * the caller; the codes are always their own.
 */
@ExecuteOn(TaskExecutors.BLOCKING)
@Controller("/account/recovery-codes")
class RecoveryCodesController {

    private final MfaService mfaService;

    RecoveryCodesController(MfaService mfaService) {
        this.mfaService = mfaService;
    }

    @Post(produces = MediaType.APPLICATION_JSON)
    HttpResponse<Map<String, Object>> generate(HttpRequest<?> request) {
        GenerateRecoveryCodes.Result result = mfaService.generateRecoveryCodes(
                RequestCaller.email(request),
                RequestCaller.bearerToken(request));
        return switch (result) {
            case GenerateRecoveryCodes.Result.Generated generated ->
                    HttpResponse.ok(Map.of("status", "GENERATED", "codes", generated.codes()));
            case GenerateRecoveryCodes.Result.StepUpRequired stepUp ->
                    HttpResponse.<Map<String, Object>>status(HttpStatus.FORBIDDEN)
                            .body(Map.of("status", "STEP_UP_REQUIRED", "action", stepUp.action().wire()));
            // the address comes from the token the filter has just let through, so this is a token
            // that names nobody: answered as the filter answers a request with no caller
            case GenerateRecoveryCodes.Result.UnreadableCaller unreadable ->
                    HttpResponse.<Map<String, Object>>status(HttpStatus.UNAUTHORIZED)
                            .body(Refusal.of("NOT_AUTHENTICATED"));
        };
    }

    @Get(produces = MediaType.APPLICATION_JSON)
    HttpResponse<Map<String, Object>> remaining(HttpRequest<?> request) {
        return switch (mfaService.unusedRecoveryCodes(RequestCaller.email(request))) {
            case CountUnusedRecoveryCodes.Result.Unused unused ->
                    HttpResponse.ok(Map.of("unused", unused.count()));
            // the address comes from the token the filter has just let through, so this is a token
            // that names nobody: answered as the filter answers a request with no caller
            case CountUnusedRecoveryCodes.Result.UnreadableCaller unreadable ->
                    HttpResponse.<Map<String, Object>>status(HttpStatus.UNAUTHORIZED)
                            .body(Refusal.of("NOT_AUTHENTICATED"));
        };
    }
}
