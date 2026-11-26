package com.jrobertgardzinski.security.application.identity;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.security.domain.vo.Caller;
import com.jrobertgardzinski.security.domain.vo.IpAddress;
import com.jrobertgardzinski.security.usecase.identity.DescribeCaller;
import com.jrobertgardzinski.security.usecase.identity.DisplayNames;

import java.util.Arrays;

/**
 * The bridge for the two questions the rest of the estate asks about people: who the caller is,
 * and what to call the accounts behind a list of ids. Strings in; what comes back is what the use
 * case answered.
 */
public final class IdentityService {

    private final DescribeCaller describeCaller;
    private final DisplayNames displayNames;

    public IdentityService(
                    DescribeCaller describeCaller,
                    DisplayNames displayNames) {
        this.describeCaller = describeCaller;
        this.displayNames = displayNames;
    }

    public DescribeCaller.Profile me(String callerEmail) {

        return describeCaller.execute(
                new Caller(
                        Email.of(callerEmail)));
    }

    /** {@code commaSeparatedIds} as the query carried it: blanks are dropped. */
    public DisplayNames.Result displayNames(String commaSeparatedIds, String ipAddress) {

        return displayNames.execute(
                () -> Arrays.stream(commaSeparatedIds.split(","))
                        .map(String::trim)
                        .filter(id -> !id.isEmpty())
                        .map(UserId::of)
                        .toList(),
                () -> IpAddress.of(ipAddress));
    }
}
