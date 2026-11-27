package com.jrobertgardzinski.security.application.identity;

import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.security.domain.vo.Caller;
import com.jrobertgardzinski.security.domain.vo.IpAddress;
import com.jrobertgardzinski.security.orchestration.identity.DescribeCaller;
import com.jrobertgardzinski.security.orchestration.identity.DisplayNames;

import java.util.Arrays;

/**
 * The bridge for the two questions the rest of the estate asks about people: who the caller is,
 * and what to call the accounts behind a list of ids. Strings in; what comes back is what the use
 * case answered.
 */
public final class IdentityService {

    private final OrchestrationRunner runner;
    private final DescribeCaller describeCaller;
    private final DisplayNames displayNames;

    public IdentityService(
                    OrchestrationRunner runner,
                    DescribeCaller describeCaller,
                    DisplayNames displayNames) {
        this.runner = runner;
        this.describeCaller = describeCaller;
        this.displayNames = displayNames;
    }

    public DescribeCaller.Profile me(String callerEmail) {

        return runner.run(
                describeCaller,
                new DescribeCaller.Input(
                        new Caller(
                                Email.of(callerEmail))));
    }

    /** {@code commaSeparatedIds} as the query carried it: blanks are dropped. */
    public DisplayNames.Result displayNames(String commaSeparatedIds, String ipAddress) {

        return runner.run(
                displayNames,
                new DisplayNames.Input(
                        () -> Arrays.stream(commaSeparatedIds.split(","))
                                .map(String::trim)
                                .filter(id -> !id.isEmpty())
                                .map(UserId::of)
                                .toList(),
                        () -> IpAddress.of(ipAddress)));
    }
}
