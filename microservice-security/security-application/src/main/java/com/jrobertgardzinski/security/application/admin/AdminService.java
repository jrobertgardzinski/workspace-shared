package com.jrobertgardzinski.security.application.admin;

import com.jrobertgardzinski.security.domain.vo.token.AccessToken;
import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.security.domain.vo.Caller;
import com.jrobertgardzinski.security.domain.vo.Role;
import com.jrobertgardzinski.security.orchestration.mfa.ResetFactors;
import com.jrobertgardzinski.security.orchestration.roles.SetUserRoles;
import com.jrobertgardzinski.security.orchestration.settings.ListPasswordPolicy;
import com.jrobertgardzinski.security.orchestration.settings.ListSettings;
import com.jrobertgardzinski.security.orchestration.settings.SetPasswordMinLength;
import com.jrobertgardzinski.security.orchestration.settings.SetSetting;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The bridge for an administrator's levers: other people's roles and factors, and the rules the
 * running system may be told. Strings in; what comes back is what the use case decided.
 *
 * <p>Every lever has the same two gates, in the same order, and both are the use case's: the
 * caller must be an ADMIN, and must have just stepped up for this very action. So each lever that
 * writes takes the bearer token as sent, when there was one.
 */
public final class AdminService {

    private final OrchestrationRunner runner;
    private final ResetFactors resetFactors;
    private final SetUserRoles setUserRoles;
    private final ListSettings listSettings;
    private final ListPasswordPolicy listPasswordPolicy;
    private final SetSetting setSetting;
    private final SetPasswordMinLength setPasswordMinLength;

    public AdminService(
                    OrchestrationRunner runner,
                    ResetFactors resetFactors,
                    SetUserRoles setUserRoles,
                    ListSettings listSettings,
                    ListPasswordPolicy listPasswordPolicy,
                    SetSetting setSetting,
                    SetPasswordMinLength setPasswordMinLength) {
        this.runner = runner;
        this.resetFactors = resetFactors;
        this.setUserRoles = setUserRoles;
        this.listSettings = listSettings;
        this.listPasswordPolicy = listPasswordPolicy;
        this.setSetting = setSetting;
        this.setPasswordMinLength = setPasswordMinLength;
    }

    public ResetFactors.Result resetFactors(String callerEmail, Optional<String> accessToken, String userEmail) {

        return runner.run(
                resetFactors,
                new ResetFactors.Input(
                        () -> new Caller(Email.of(callerEmail)),
                        () -> accessToken.map(AccessToken::new).orElseThrow(IllegalArgumentException::new),
                        () -> Email.of(userEmail)));
    }

    /** {@code roles} are the names as the request carried them, when it carried a list. */
    public SetUserRoles.Result setRoles(
                    String callerEmail,
                    Optional<String> accessToken,
                    String userEmail,
                    Optional<List<String>> roles) {

        return runner.run(
                setUserRoles,
                new SetUserRoles.Input(
                        () -> new Caller(Email.of(callerEmail)),
                        () -> accessToken.map(AccessToken::new).orElseThrow(IllegalArgumentException::new),
                        () -> Email.of(userEmail),
                        () -> roles.map(AdminService::rolesOf).orElseThrow(IllegalArgumentException::new)));
    }

    public ListSettings.Result settings(String callerEmail) {

        return runner.run(
                listSettings,
                new ListSettings.Input(
                        () -> new Caller(Email.of(callerEmail))));
    }

    public ListPasswordPolicy.Result passwordPolicy(String callerEmail) {

        return runner.run(
                listPasswordPolicy,
                new ListPasswordPolicy.Input(
                        () -> new Caller(Email.of(callerEmail))));
    }

    /** {@code value} is the text of what the request carried, when it carried any. */
    public SetSetting.Result setSetting(
                    String callerEmail,
                    Optional<String> accessToken,
                    String key,
                    Optional<String> value) {

        return runner.run(
                setSetting,
                new SetSetting.Input(
                        () -> new Caller(Email.of(callerEmail)),
                        () -> accessToken.map(AccessToken::new).orElseThrow(IllegalArgumentException::new),
                        key,
                        value));
    }

    /** {@code value} is the text of what the request carried, when it carried any. */
    public SetPasswordMinLength.Result setPasswordMinLength(
                    String callerEmail,
                    Optional<String> accessToken,
                    Optional<String> value) {

        return runner.run(
                setPasswordMinLength,
                new SetPasswordMinLength.Input(
                        () -> new Caller(Email.of(callerEmail)),
                        () -> accessToken.map(AccessToken::new).orElseThrow(IllegalArgumentException::new),
                        () -> value.map(String::trim).map(Integer::parseInt).orElseThrow(IllegalArgumentException::new)));
    }

    /** The roles the names stand for; a name that is not a role makes no set of roles. */
    private static Set<Role> rolesOf(List<String> names) {

        return names.stream()
                .map(name -> Role.valueOf(name.trim().toUpperCase(Locale.ROOT)))
                .collect(Collectors.toUnmodifiableSet());
    }

}
